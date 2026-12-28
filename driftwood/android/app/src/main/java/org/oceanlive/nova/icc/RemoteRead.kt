package org.oceanlive.nova.icc

/**
 * Which of remote diagnostics' shell commands may run while the car isn't in Park (icc/RemoteDiag.kt): only those that surely
 * just read, on the owner's own car. It goes by a list of what is allowed, word by word; whatever isn't on it waits for Park.
 */
object RemoteRead {
    /** Why [cmd] doesn't run now; null: it runs. In Park everything does; outside it only what [allowed] knows, and only on the [owners] car. */
    fun refusal(cmd: String, parked: Boolean, owners: Boolean, gear: String): String? = when {
        parked -> null
        !owners -> "(refused: shell commands run only in Park, gear $gear)"
        allowed(cmd.trim()) -> null
        else -> "(refused: outside Park only commands run that surely just read, gear $gear. $LIST)"
    }

    private const val LIST = "Those are getprop, logcat -d, ps, date, uptime, df and dumpsys of a few services, joined by ; or &&, each with grep, head, tail, cut, sort, uniq, wc or tr after a |"

    /** Every part of the line is on the list. */
    fun allowed(cmd: String): Boolean = parts(cmd)?.all { if (it.filter) filters(it.words) else reads(it.words) } == true

    // ---- the line, cut as the shell cuts it ----

    /** One command of the line. [filter]: it gets what the one before it prints. */
    private class Part(val filter: Boolean, val words: List<String>)

    /** Never in a line, not in quotes either: with them the shell would do more than run these words. */
    private const val NEVER = "`$\\<>(){}#~"
    private const val LONGEST = 1_000

    /** The commands of [line]; null: something in it is not for a line that only reads. */
    private fun parts(line: String): List<Part>? {
        if (line.length > LONGEST || line.any { it !in ' '..'~' || it in NEVER }) return null
        val out = ArrayList<Part>()
        var words = ArrayList<String>(); var word: StringBuilder? = null; var quote: Char? = null; var filter = false
        fun endWord() { word?.let { words.add(it.toString()) }; word = null }
        /** False: there was no command. */
        fun endPart(nextFilters: Boolean): Boolean {
            endWord()
            if (words.isEmpty()) return false
            out.add(Part(filter, words)); words = ArrayList(); filter = nextFilters
            return true
        }
        fun add(c: Char) { word = (word ?: StringBuilder()).append(c) }
        var i = 0
        while (i < line.length) {
            val c = line[i++]; val next = line.getOrNull(i)
            when {
                quote != null -> if (c == quote) quote = null else add(c)
                c == '"' || c == '\'' -> { quote = c; word = word ?: StringBuilder() }
                c == ' ' -> endWord()
                c in "*?[" -> return null                                  // names of files
                c == ';' -> if (!endPart(false)) return null
                c == '&' -> { if (next != '&' || !endPart(false)) return null; i++ }
                c == '|' -> if (next == '|' || next == '&' || !endPart(true)) return null
                else -> add(c)
            }
        }
        return if (quote == null && endPart(false)) out else null
    }

    // ---- the words of one command ----

    /** The plain words among [a]; null: there is an option that is neither one of [flags] nor one of [values] with a value it takes. */
    private fun plain(a: List<String>, flags: Regex, values: Map<String, Regex> = emptyMap()): List<String>? {
        val rest = ArrayList<String>()
        var i = 0
        while (i < a.size) {
            val w = a[i++]; val value = values[w]
            when {
                value != null -> if (a.getOrNull(i++)?.let(value::matches) != true) return null
                flags.matches(w) -> {}
                w.startsWith("-") -> return null
                else -> rest.add(w)
            }
        }
        return rest
    }

    private val PROP = Regex("[A-Za-z0-9][A-Za-z0-9_.-]*")
    private val LOG_FLAGS = Regex("-[ds]")
    private val LOG_VALUES = mapOf("-v" to Regex("[A-Za-z]+"), "-b" to Regex("[a-z,]+"), "-t" to Regex("[0-9][0-9:. -]*"), "-T" to Regex("[0-9][0-9:. -]*"), "-e" to Regex("[^-].*"))
    private val LOG_TAG = Regex("([A-Za-z0-9_][A-Za-z0-9_./-]*|\\*):[VDIWEFS]")
    private val PS_FLAGS = Regex("-[AefT]+")
    private val PS_VALUES = mapOf("-o" to Regex("[A-Za-z0-9_,%:]+"), "-p" to Regex("[0-9,]+"))
    private val DF_FLAGS = Regex("-[hk]")

    /** A command that starts a line, or stands after ; or &&. */
    private fun reads(w: List<String>): Boolean {
        val a = w.drop(1)
        return when (w[0]) {
            "getprop" -> a.isEmpty() || a.size == 1 && PROP.matches(a[0])
            // (without -d it never ends)
            "logcat" -> "-d" in a && plain(a, LOG_FLAGS, LOG_VALUES)?.all(LOG_TAG::matches) == true
            "ps" -> plain(a, PS_FLAGS, PS_VALUES)?.isEmpty() == true
            // (any other word would set the clock)
            "date" -> a.isEmpty() || a.size == 1 && a[0].length > 1 && a[0].startsWith("+")
            "uptime" -> a.isEmpty()
            "df" -> plain(a, DF_FLAGS)?.isEmpty() == true
            "dumpsys" -> dumps(a)
            else -> false
        }
    }

    /** A second look at what the list below lets through: none of these is anywhere in it, not in the middle of a name either. */
    private val CHANGES = listOf("set", "reset", "enable", "disable", "force", "clear", "write")
    private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_.]*")
    private val SERVICE = Regex("[A-Za-z][A-Za-z0-9_./]*")

    private fun dumps(a: List<String>): Boolean {
        if (a.isEmpty() || a.any { w -> CHANGES.any { it in w.lowercase() } }) return false
        val more = a.drop(1)
        return when (a[0]) {
            "display", "SurfaceFlinger", "media_session", "cpuinfo", "clusterproxyservice" -> more.isEmpty()
            "window" -> more.isEmpty() || more.size == 1 && more[0] in setOf("displays", "windows")
            "meminfo" -> more.isEmpty() || more.size == 1 && PACKAGE.matches(more[0])
            "activity" -> more.size == 1 && more[0] in setOf("activities", "services") || more.size == 2 && more[0] == "service" && SERVICE.matches(more[1])
            else -> false
        }
    }

    private val NUMBER = Regex("[0-9]{1,6}")
    private val GREP_FLAGS = Regex("-[EFicnovwxhqs]+|-[ABCm][0-9]{1,6}")
    private val GREP_VALUES = mapOf("-A" to NUMBER, "-B" to NUMBER, "-C" to NUMBER, "-m" to NUMBER, "-e" to Regex("[^-].*"))
    private val LINES = Regex("-[0-9]{1,6}|-n[0-9]{1,6}")
    private val SORT_FLAGS = Regex("-[nru]+|-k[0-9.,nr]+|-t.")
    private val SORT_VALUES = mapOf("-k" to Regex("[0-9.,nr]+"), "-t" to Regex("."))
    private val UNIQ_FLAGS = Regex("-[cdui]+")
    private val WC_FLAGS = Regex("-[lwcm]+")
    private val PLACES = Regex("[0-9,-]*[0-9][0-9,-]*")
    private val CUT_FLAGS = Regex("-[cf][0-9,-]*[0-9][0-9,-]*|-d.|-s")
    private val CUT_VALUES = mapOf("-c" to PLACES, "-f" to PLACES, "-d" to Regex("."))
    private val TR_FLAGS = Regex("-[dsc]+")

    /** A command after a |: it works on what it is given. A plain word more would be a file, to read or to write. */
    private fun filters(w: List<String>): Boolean {
        val a = w.drop(1)
        return when (w[0]) {
            "grep" -> plain(a, GREP_FLAGS, GREP_VALUES)?.let { it.size + a.count { o -> o == "-e" } == 1 } == true
            "head", "tail" -> plain(a, LINES, mapOf("-n" to NUMBER))?.isEmpty() == true
            "sort" -> plain(a, SORT_FLAGS, SORT_VALUES)?.isEmpty() == true
            "uniq" -> plain(a, UNIQ_FLAGS)?.isEmpty() == true
            "wc" -> plain(a, WC_FLAGS)?.isEmpty() == true
            "cut" -> plain(a, CUT_FLAGS, CUT_VALUES)?.isEmpty() == true
            "tr" -> plain(a, TR_FLAGS)?.let { it.size in 1..2 && it.all(String::isNotEmpty) } == true
            else -> false
        }
    }
}
