package org.oceanlive.nova.car

import android.content.Context
import java.io.BufferedReader
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * The US utilities' home plans that come with Driftwood: assets/rates/us_rates.txt, made by tools/energy-rates/make_rates.py (which
 * says what is in it) from Wattalog, which has them from OpenEI, from Ratebook and from the utilities' own tariffs. Read only while the driver looks at the
 * plans, never at the start: the utilities' names first, then the one utility's plans. Off the main thread.
 */
object RateBook {
    const val FILE = "rates/us_rates.txt"
    /** The source, as Driftwood names it. */
    const val CREDIT = "Plans: Wattalog (github.com/cariacou/wattalog), from OpenEI, Ratebook and the utilities' own tariffs, shortened"

    /**
     * [number]: the utility's at the US Energy Information Administration, by which its picture is found (UtilityIcons.kt); empty if it has none.
     * [checked]: when its own tariff was read; null: never. [changes]: from then on none of its checked prices is sure any more; null: not known.
     */
    class Utility(val place: Int, val name: String, val plans: Int, val updated: LocalDate?, val number: String = "", val checked: LocalDate? = null, val changes: LocalDate? = null) {
        /** The name as [find] goes through it, taken apart once. */
        internal val words by lazy(LazyThreadSafetyMode.PUBLICATION) { words(name) }
        internal val run by lazy(LazyThreadSafetyMode.PUBLICATION) { words.joinToString("") }
    }
    /** [was]: what it was called in earlier lists, where another name stands now. */
    class Plan(val name: String, val since: LocalDate?, val updated: LocalDate?, val tariff: Tariff, val was: List<String> = emptyList())

    fun utilities(context: Context): List<Utility> = open(context) { utilities(it) }.orEmpty()
    /** The number of the utility a saved plan names, which is exactly as it is called here. */
    fun number(context: Context, utility: String): String = utilities(context).firstOrNull { it.name == utility }?.number.orEmpty()
    fun plans(context: Context, of: Utility): List<Plan> = open(context) { plans(it, of) }.orEmpty()
    /** A saved plan as it is listed today; null: no longer, or the driver's own. */
    fun today(context: Context, saved: Tariff): Tariff? = utilities(context).firstOrNull { it.name == saved.utility }?.let { same(plans(context, it), saved) }
    internal fun same(plans: List<Plan>, saved: Tariff): Tariff? =
        (plans.filter { it.name == saved.plan }.let { p -> p.firstOrNull { it.tariff.part == saved.part } ?: p.firstOrNull() } ?: plans.firstOrNull { saved.plan in it.was })?.tariff
    private fun <T> open(c: Context, read: (BufferedReader) -> T): T? = runCatching { c.applicationContext.assets.open(FILE).bufferedReader().use(read) }.getOrNull()

    internal fun utilities(r: BufferedReader): List<Utility> {
        require(r.readLine().startsWith("driftwood-rates 1 "))
        val out = ArrayList<Utility>(2_700)
        while (true) {
            val f = r.readLine()?.takeIf { it.isNotEmpty() }?.split('\t') ?: return out
            out += Utility(out.size, f[0], f[1].toInt(), date(f[2]), f.getOrElse(3) { "" }, date(f.getOrElse(4) { "" }), date(f.getOrElse(5) { "" }))
        }
    }

    internal fun plans(r: BufferedReader, of: Utility): List<Plan> {
        val head = "=${of.place}"
        while (true) if ((r.readLine() ?: return emptyList()) == head) break
        val out = ArrayList<Plan>(of.plans)
        while (true) {
            val line = r.readLine()?.takeIf { !it.startsWith('=') } ?: return out
            plan(line, of)?.let { out += it }
        }
    }

    private fun plan(line: String, of: Utility): Plan? = runCatching {
        val f = line.split('\t')
        val prices = f[4].split(',').map { it.toDouble() }
        val (seasons, months) = Tariff.hoursOf(f.getOrElse(5) { "" }, prices.size)!!
        val (holidays, monday) = Tariff.daysOf(f.getOrElse(6) { "" })
        val since = date(f[1]); val updated = date(f[2])
        val t = Tariff(prices, seasons, months, holidays, monday, of.name, f[0], since, updated, 't' in f[3], 'd' in f[3], 'p' in f[3], 'c' in f[3], workSaturday = Tariff.workSaturday(f.getOrElse(6) { "" }), changes = date(f.getOrElse(8) { "" }))
        Plan(f[0], since, updated, t.copy(listed = t.terms), f.getOrElse(7) { "" }.split('|').filter { it.isNotEmpty() })
    }.getOrNull()
    private fun date(t: String): LocalDate? = t.takeIf { it.length == 8 }?.let { runCatching { LocalDate.parse(it, DateTimeFormatter.BASIC_ISO_DATE) }.getOrNull() }

    /**
     * Pure: the utilities for what was typed, those with recent plans first, then the best: by the beginnings of the words, also run together, so that "sdge",
     * "con ed" and "ladwp" find theirs, else anywhere in the name; of equal ones those with more plans. Everything for nothing typed.
     */
    fun find(all: List<Utility>, typed: String): List<Utility> {
        val q = letters(typed)
        val newest = all.mapNotNull { it.updated }.maxOrNull()
        val old = { u: Utility -> newest != null && oldPlan(u.updated, newest) }
        if (q.isEmpty()) return all.sortedBy(old)
        return all.mapNotNull { u ->
            val words = u.words
            val rank = when {
                starts(q, words, 0) -> 0
                words.indices.any { starts(q, words, it) } -> 1
                q.length > 2 && q in u.run -> 2
                else -> null
            }
            rank?.let { it to u }
        }.sortedWith(compareBy({ old(it.second) }, { it.first }, { -it.second.plans })).map { it.second }
    }
    private fun letters(t: String) = t.lowercase().filter { it.isLetterOrDigit() }
    private fun words(name: String) = name.lowercase().split(BETWEEN).filter { it.isNotEmpty() && it !in SMALL }
    private val BETWEEN = Regex("[^\\p{L}\\p{N}]+")
    private val SMALL = setOf("of", "and", "the")
    /** Whether [q] is made of the beginnings of [words] from [i] on, none left out. */
    private fun starts(q: String, words: List<String>, i: Int): Boolean {
        if (q.isEmpty()) return true
        val w = words.getOrNull(i) ?: return false
        return (w.commonPrefixWith(q).length downTo 1).any { starts(q.drop(it), words, i + 1) }
    }
}
