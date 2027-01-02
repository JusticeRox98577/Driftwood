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
    DANISH("da", "🇩🇰 Dansk", "DK"),
    GERMAN("de", "🇩🇪 Deutsch", "DE"),
    SPANISH("es", "🇪🇸 Español", "ES"),
    FRENCH("fr", "🇫🇷 Français", "FR"),
    NORWEGIAN("nb", "🇳🇴 Norsk", "NO"),
    DUTCH("nl", "🇳🇱 Nederlands", "NL"),
    SWEDISH("sv", "🇸🇪 Svenska", "SE"),
    FINNISH("fi", "🇫🇮 Suomi", "FI"),
    ITALIAN("it", "🇮🇹 Italiano", "IT"),
    PORTUGUESE("pt", "🇵🇹 Português", "PT"),
    CZECH("cs", "🇨🇿 Čeština", "CZ"),
    POLISH("pl", "🇵🇱 Polski", "PL"),
    UKRAINIAN("uk", "🇺🇦 Українська", "UA"),
    RUSSIAN("ru", "🇷🇺 Русский", "RU"),
    TURKISH("tr", "🇹🇷 Türkçe", "TR"),
    ARABIC("ar", "🇸🇦 العربية", "SA"),
    JAPANESE("ja", "🇯🇵 日本語", "JP"),
    KOREAN("ko", "🇰🇷 한국어", "KR"),
    CHINESE("zh", "🇨🇳 简体中文", "CN"),
    CHINESE_TRADITIONAL("zh-TW", "🇹🇼 繁體中文", "TW");

    companion object {
        /** The one for a language code of Android's: Norwegian has three. Null: Driftwood hasn't got it. */
        fun of(code: String): Tongue? = (if (code == "no" || code == "nn") "nb" else code).let { c -> entries.firstOrNull { it.code == c } }

        /** The one for a car set to [car]: Chinese is written in two ways, by the script the car names, else by its country. */
        fun of(car: Locale): Tongue? =
            if (car.language == "zh" && (car.script == "Hant" || car.script.isEmpty() && car.country in TRADITIONAL)) CHINESE_TRADITIONAL else of(car.language)

        private val TRADITIONAL = setOf("TW", "HK", "MO")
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
    /** [map] when its words run from right to left. */
    @Volatile private var rtlMap: Map<String, String>? = null
    /** Which of a word's three forms goes with a number: null, the language has no use for it. */
    @Volatile private var plural: ((String) -> Int)? = null

    /** The car's own language and country, from before Driftwood changed anything: the units, the voice and the dates go by them. */
    private val own: Locale = Locale.getDefault()
    @Volatile private var changed = false

    /** The last lines looked up by a pattern, also those that have none: the driver display draws the same few many times a second. */
    private const val KEEP = 400
    private val found = object : LinkedHashMap<String, String>(KEEP, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > KEEP
    }

    /** The notes that were cut to a line (stockLine), by that line: the table has the whole ones. */
    private val notes = object : LinkedHashMap<String, String>(KEEP, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > 2 * KEEP
    }

    /** [line] is what [note] was cut to: in another language it is the first sentence of the whole note's translation, unless the table has the line itself. */
    internal fun cut(line: String, note: String) { if (line != note) synchronized(found) { if (notes.put(line, note) != note) found.remove(line) } }

    private fun ofNote(line: String): String? {
        val note = synchronized(found) { notes[line] } ?: return null
        return t(note).takeIf { it != note }?.let(FirstSentence::of)?.ifBlank { null }
    }

    val translated: Boolean get() = on

    fun load(context: Context) {
        val saved = context.getSharedPreferences("nova", Context.MODE_PRIVATE).getString(PREF, SYSTEM) ?: SYSTEM
        choiceFlow.value = saved
        apply(context)
    }

    /** Tests: load a translation table without assets. */
    internal fun loadJson(json: String, translated: Boolean = true, code: String = "") {
        on = translated; read = ""
        readJson(json, code)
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
    internal fun pick(choice: String, car: Locale): String = (Tongue.of(choice) ?: Tongue.of(car) ?: Tongue.ENGLISH).code

    /**
     * Pure: the locale to set for [lang] in a car set to [car], or null to leave everything alone, as for everybody with
     * English or the car's own language. The country stays the car's: another language makes nobody's miles kilometres.
     * Arabic is written with the digits 0 to 9, as the car's own screens have them, also where its country has others.
     */
    internal fun localeFor(lang: String, car: Locale): Locale? {
        val t = Tongue.of(lang) ?: return null
        val own = Tongue.of(car) == t
        if (t == Tongue.ENGLISH || own && (t != Tongue.ARABIC || car.getUnicodeLocaleType("nu") == "latn")) return null
        return Locale.Builder().setLanguage(t.code.substringBefore('-')).setRegion(car.country.takeIf { it.length == 2 } ?: t.country).apply {
            if (t == Tongue.CHINESE_TRADITIONAL) setScript("Hant")      // its own shapes of the characters, in any country
            if (t == Tongue.ARABIC) setUnicodeLocaleKeyword("nu", "latn")
        }.build()
    }

    /** The process' locale follows [localeFor], and goes back to the car's own when that is null. */
    private fun locale(): Locale? {
        val l = localeFor(code(), own)
        if (l != null) { Locale.setDefault(l); changed = true } else if (changed) { Locale.setDefault(own); changed = false }
        return l
    }

    /** The words now run from right to left (ui/Reading.kt). */
    val rightToLeft: Boolean get() = on && map === rtlMap

    /** [words] in capitals, as the language has them: Turkish has an İ of its own. */
    fun upper(words: String): String = if (on) words.uppercase(Locale.getDefault()) else words.uppercase()

    /** [base] itself, or with another language one that differs from it in the language alone (an empty configuration: size, turn and night stay live). */
    fun wrap(base: Context): Context {
        val l = locale() ?: return base
        return base.createConfigurationContext(Configuration().apply { setLocale(l); setLayoutDirection(Locale.ENGLISH) })
    }

    private const val STEP = " › "
    private const val BESIDE = "  ·  "

    /** [en] in the current language. */
    fun t(en: String): String {
        if (!on || en.isEmpty()) return en
        map[en]?.let { return it }
        if (en.none { it.isLetter() }) return en
        synchronized(found) { found[en] }?.let { return it }
        // it is looked up once more where it is drawn, and stays what it is
        ofNote(en)?.let { said -> synchronized(found) { found[en] = said; found[said] = said }; return said }
        // "‹  Trips", "Details  ›": the words with their arrow
        for (mark in MARKS) {
            if (en.startsWith(mark)) return mark + t(en.removePrefix(mark))
            if (en.endsWith(mark)) return t(en.removeSuffix(mark)) + mark
        }
        // where a setting is, "General › More › Driving side": each step by itself, as its own page writes it
        val said = if (STEP in en) en.split(STEP).joinToString(STEP) { t(it) } else long(en) ?: joined(en) ?: matchTemplate(en)
            // two lines in one, "Update check failed  ·  Build 55", too long for the table's pattern of them
            ?: if (BESIDE in en) en.split(BESIDE).joinToString(BESIDE) { t(it) } else en
        return said.also { synchronized(found) { found[en] = it } }
    }

    /** [en], a line of the table with {0} in it, in the current language and filled with [words], which are in that language already. */
    fun fill(en: String, vararg words: String): String = words.foldIndexed(t(en)) { i, said, word -> said.replace("{$i}", word) }

    /** [en] as one text of the table that has several sentences itself: before its sentences are looked up one by one. */
    private fun long(en: String): String? = if (NEXT !in en) null else templates.firstNotNullOfOrNull { t -> if (t.sentences) t.fill(en) else null }

    /** Several texts in one, "AUTO · Fan 3" or sentence after sentence: each by itself, if the table has them all. */
    private fun joined(en: String): String? {
        if (DOT in en) en.split(DOT).map { said(it) ?: return null }.let { return it.joinToString(DOT) }
        if (NEXT !in en && !en.endsWith(".")) {
            // "Parking brake: The car doesn't report it", a name of the table and what is said of it
            val at = en.indexOf(": ").takeIf { it > 0 } ?: return null
            return (map[en.take(at)] ?: return null) + colon + (said(en.drop(at + 2)) ?: return null)
        }
        val parts = en.split(NEXT)
        val out = StringBuilder()
        for ((i, part) in parts.withIndex()) {
            val bare = part.removeSuffix(".")
            val ends = i < parts.lastIndex || bare != part
            val words = if (!ends) said(bare) ?: return null
                else map["$bare."] ?: matchTemplate("$bare.", stop = true) ?: (said(bare) ?: return null).let { if (it.last() in ".。!?…") it else it + stop }
            if (out.isNotEmpty() && !out.endsWith("。")) out.append(' ')
            out.append(words)
        }
        return out.toString()
    }

    private fun said(part: String): String? = map[part] ?: if (part.none { it.isLetter() }) part else matchTemplate(part, stop = false)

    /** "Video card firmware 1.2" in a line: a name of the table and its version. */
    private fun versioned(en: String): String? = VERSION.matchEntire(en)?.let { m -> map[m.groupValues[1]]?.plus(m.groupValues[2]) }
    private val VERSION = Regex("""(.+)( v?\d\S*)""")

    /** "left vent, right vent and roof" in a line: the words of the table, in its own "and". */
    private fun list(en: String): String? {
        val parts = en.split(", ", AND).takeIf { it.size > 1 } ?: return null
        val words = parts.map { map[it] ?: it.takeIf { w -> w.first().isDigit() }?.let { w -> matchTemplate(w, nested = true) } ?: return null }
        return if (AND in en) words.dropLast(1).joinToString(comma) + (map[AND] ?: return null) + words.last() else words.joinToString(comma)
    }

    private const val DOT = " · "
    private const val NEXT = ". "
    private const val AND = " and "
    /** The end of a sentence. */
    private var stop = "."
    /** Between a name and what is said of it. */
    private var colon = ": "
    /** Between the words of a list. */
    var comma = ", "
        private set

    /** A [value] in a line put together from parts: inside an Arabic one it still runs from the left. */
    fun value(value: String): String = if (rightToLeft) Reading.own(value) else value

    private val MARKS = listOf("‹  ", "  ›", " ↗")

    fun t(en: CharSequence): CharSequence = t(en.toString())

    /** The table is read only for those who want it: it is half a megabyte, at the very start. */
    private fun apply(context: Context) {
        val code = code()
        if (code != EN && read != code) {
            readJson(runCatching { context.assets.open("lang/$code.json").bufferedReader().use { it.readText() } }.getOrDefault("{}"), code)
            read = code
        }
        on = code != EN
    }

    private fun readJson(json: String, code: String) {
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
        rtlMap = exact.takeIf { code == Tongue.ARABIC.code }
        plural = Plurals.of(code)
        stop = if (Tongue.of(code) in listOf(Tongue.JAPANESE, Tongue.CHINESE, Tongue.CHINESE_TRADITIONAL)) "。" else "."
        colon = when (code) { "fr" -> " : "; "zh", "zh-TW" -> "："; else -> ": " }
        comma = when (code) { "ar" -> "، "; "ja", "zh", "zh-TW" -> "、"; else -> ", " }
        templates = temps.sortedByDescending { it.literal }
        synchronized(found) { found.clear() }
    }

    /** [stop]: only those that end with a full stop, or only those that don't; null: all. */
    private fun matchTemplate(en: String, nested: Boolean = false, stop: Boolean? = null): String? {
        for (t in templates) if (stop == null || t.stop == stop) t.fill(en, nested)?.let { return it }
        return null
    }

    /** [label]: "Failed: {0}", a name and what it is: no English sentence of another kind begins like that. */
    private class Template(val regex: Regex, val words: String, val literal: Int, val label: Boolean, val stop: Boolean, val sentences: Boolean) {
        /** [nested]: a captured word may itself be a short template, such as "24 h" inside a longer line. */
        fun fill(en: String, nested: Boolean = false): String? {
            val m = regex.matchEntire(en) ?: return null
            val groups = m.groupValues.drop(1)
            // Short keys such as "Open {0}" or "{0} of {1}" must not eat a whole English sentence.
            if (!groupsFit(en, groups)) return null
            var out = Plurals.fill(words, groups, plural)
            groups.forEachIndexed { i, g ->
                val word = map[g] ?: ofNote(g) ?: versioned(g) ?: list(g) ?: if (nested) null else joined(g) ?: matchTemplate(g, nested = true)
                out = out.replace("{$i}", (word ?: g).let { if (rightToLeft) Reading.own(it) else it })
            }
            return out
        }

        private fun groupsFit(en: String, groups: List<String>): Boolean {
            if (literal >= 12 || label || groups.all { it in map }) return true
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
            private val LABEL = Regex("""[^{}]{3,}: \{0\}""")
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
                return Template(Regex(pattern.toString()), words, literal, LABEL.matches(en), en.endsWith('.'), literal >= 12 && parts.any { NEXT in it })
            }
        }
    }
}

/**
 * A counted word in its three forms, written in a translation as `{0} {0:поездка|поездки|поездок}`: for one, for a few, for
 * many, by the number that stands for {0}. Only the languages that need it have such words.
 */
internal object Plurals {
    private val WORD = Regex("""\{(\d+):([^{}|]*)\|([^{}|]*)\|([^{}|]*)\}""")
    private val THOUSANDS = Regex("""(?<=\d)[\s.,\u00A0\u202F](?=\d{3}(?!\d))""")

    /** [words] with each counted word in the form for its number. */
    fun fill(words: String, groups: List<String>, form: ((String) -> Int)?): String =
        if (form == null || ":" !in words) words else WORD.replace(words) { m -> m.groupValues[2 + form(groups.getOrNull(m.groupValues[1].toInt()).orEmpty())] }

    /** The form, 0 to 2, for a number as it is shown ("1", "1,234", "2.5"), in the language [code]; null: it has no such words. */
    fun of(code: String): ((String) -> Int)? = when (code) {
        "ru", "uk" -> slavic { n -> if (n % 10 == 1L && n % 100 != 11L) 0 else if (n % 10 in 2..4 && n % 100 !in 12..14) 1 else 2 }
        "pl" -> slavic { n -> if (n == 1L) 0 else if (n % 10 in 2..4 && n % 100 !in 12..14) 1 else 2 }
        "cs" -> slavic { n -> if (n == 1L) 0 else if (n in 2..4) 1 else 2 }
        "ar" -> { s -> whole(s)?.let { n -> if (n % 100 in 3..10) 1 else if (n % 100 >= 11) 2 else 0 } ?: 0 }
        else -> null
    }

    /** A number with decimals takes the word for a few; what is no number takes the one for many. */
    private fun slavic(form: (Long) -> Int): (String) -> Int = { s -> whole(s)?.let(form) ?: if (s.any { it.isDigit() }) 1 else 2 }

    private fun whole(s: String): Long? = s.trim().replace(THOUSANDS, "").trimStart('-', '−', '+').toLongOrNull()
}

/** Help and What's new read their files again after a language change. */
internal object HelpReload {
    private val n = MutableStateFlow(0)
    val flow: StateFlow<Int> get() = n
    fun bump() { n.value = n.value + 1; HelpContent.forget() }
}
