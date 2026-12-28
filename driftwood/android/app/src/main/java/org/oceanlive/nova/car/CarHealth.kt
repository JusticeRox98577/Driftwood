package org.oceanlive.nova.car

/**
 * What one can't see from the driver's seat, in plain words: a light that doesn't work, worn brake pads, low coolant, a weak
 * key battery. Pure (CarHealthTest); car/HealthWatch.kt reads, ui/CarHealthPage.kt shows. Read only, and never a word that
 * the car is fine: "Nothing found" is all this can say.
 *
 * The signals are known by their names. A light counts as broken only when it reads 1 after this car has said 0 for it
 * before ([Seen]): a signal that has always read 1 may mean something else here, or a lamp that was dead before Driftwood came. Nobody
 * can tell which, so that is what is said ([Result.unclear]), and never "Nothing found".
 */
object CarHealth {
    /** Whether the signals were compared with a car (docs/vhal-confirmed.md); until then the page says so (OwnerPreview.tellsGuess). */
    const val CONFIRMED = false

    /** One thing to look at: its [thing], and [found], the sentence when it is wrong. [settled]: both its values are known already. */
    enum class Check(val prop: String, val thing: String, val found: String, val settled: Boolean = false) {
        BRAKE_PADS("FISKER_BUS2_ESP_BRKPADWEARWARN", "brake pads", "The brake pads are worn. Have them checked soon"),
        BRAKE_LIGHTS("FISKER_BUS2_BCM_LOBRKLAMPFLT", "brake light"),
        HIGH_BRAKE_LIGHT("FISKER_BUS2_BCM_HIBRKLAMPFLT", "high brake light"),
        COOLANT("FISKER_BUS1_ECC_COOLTLVLWARN", "coolant", "The coolant is low. Have it checked soon"),
        LEFT_LOW_BEAM("FISKER_BUS2_BCM_LELOBEAMFLT", "left low beam"),
        RIGHT_LOW_BEAM("FISKER_BUS2_BCM_RILOBEAMFLT", "right low beam"),
        LEFT_TURN("FISKER_BUS2_BCM_LETURNLAMPFLT", "left turn signal"),
        RIGHT_TURN("FISKER_BUS2_BCM_RITURNLAMPFLT", "right turn signal"),
        LEFT_HIGH_BEAM("FISKER_BUS2_BCM_LEHIBEAMFLT", "left high beam"),
        RIGHT_HIGH_BEAM("FISKER_BUS2_BCM_RIHIBEAMFLT", "right high beam"),
        LEFT_DAYLIGHT("FISKER_BUS2_BCM_LEDRLFLT", "left daytime light"),
        RIGHT_DAYLIGHT("FISKER_BUS2_BCM_RIDRLFLT", "right daytime light"),
        LEFT_PARKING("FISKER_BUS2_BCM_LEPOSNLAMPFLT", "left parking light"),
        RIGHT_PARKING("FISKER_BUS2_BCM_RIPOSNLAMPFLT", "right parking light"),
        REVERSE("FISKER_BUS2_BCM_RVSLAMPFLT", "reverse light"),
        PLATE("FISKER_BUS2_BCM_LICPLATELAMPFLT", "license plate light"),
        REAR_FOG("FISKER_BUS2_BCM_REFOGLAMPFLT", "rear fog light"),
        LEFT_FOG("FISKER_BUS2_BCM_LEFRNTFOGLAMPFLT", "left fog light"),
        RIGHT_FOG("FISKER_BUS2_BCM_RIFRNTFOGLAMPFLT", "right fog light"),
        KEY("FISKER_BUS2_PKC_BATTERYSTS", "key's battery", "The battery in your key is weak. Change it soon", settled = true);

        /** A light, which works or doesn't. */
        constructor(prop: String, light: String) : this(prop, light, "The $light doesn't work")
    }

    val NAMES: List<String> = Check.entries.map { it.prop }

    /** The checks this car has said "nothing" for at least once; kept on the car (car/HealthWatch.kt). */
    data class Seen(val quiet: Set<Check> = emptySet()) {
        fun with(raw: (Check) -> String?): Seen = (quiet + Check.entries.filter { value(raw(it)) == false }).let { if (it.size == quiet.size) this else Seen(it) }
        fun text(): String = quiet.joinToString(",") { it.name }
        companion object {
            fun of(text: String?): Seen = Seen((text ?: "").split(',').mapNotNull { n -> Check.entries.firstOrNull { it.name == n } }.toSet())
        }
    }

    /** Whether the car reports it; null: not read, or a value nobody knows. */
    private fun value(raw: String?): Boolean? = when (raw?.trim()?.toDoubleOrNull()) { 0.0 -> false; 1.0 -> true; else -> null }

    /**
     * A round over all checks: [found] the ones that are wrong, the worst first, [quiet] how many said that there is nothing, and
     * [unclear] those that say something nobody can judge yet, as this car has never said "nothing" for them.
     */
    data class Result(val found: List<Check> = emptyList(), val quiet: Int = 0, val unclear: List<Check> = emptyList()) {
        /** How many the car answered. */
        val read: Int get() = found.size + quiet + unclear.size
    }

    fun result(seen: Seen, raw: (Check) -> String?): Result {
        val v = Check.entries.associateWith { value(raw(it)) }
        val (found, unclear) = Check.entries.filter { v[it] == true }.partition { it.settled || it in seen.quiet }
        return Result(found, v.count { it.value == false }, unclear)
    }

    /** The page's headline; null result: nothing read yet. */
    fun headline(r: Result?): String = when {
        r == null || r.read == 0 -> "Not read yet"
        r.found.size == 1 -> "One thing to look at"
        r.found.isNotEmpty() -> "${r.found.size} things to look at"
        r.unclear.size == 1 -> "One thing isn't clear yet"
        r.unclear.isNotEmpty() -> "${r.unclear.size} things aren't clear yet"
        else -> "Nothing found"
    }

    /** What was looked at, under the headline: never more than was read. */
    fun line(r: Result?): String = when {
        r == null || r.read == 0 -> "It comes from the car, once it answers"
        r.read == Check.entries.size -> "Lights, brake pads, coolant and the key's battery"
        else -> "Lights, brake pads, coolant and the key's battery. ${r.read} of ${Check.entries.size} could be read"
    }

    /** So many unclear ones are named; more of them mean that the car says it another way, not that all of it is broken. */
    private const val NAMED = 4

    /** What the car says that can't be judged yet, by name: "The car says something about the brake pads that Driftwood can't judge yet. Have them checked". */
    fun unclear(r: Result?): String? {
        val names = r?.unclear.orEmpty().map { it.thing }.ifEmpty { return null }
        val list = if (names.size > NAMED) names.take(NAMED - 1).joinToString(", ") + " and ${names.size - NAMED + 1} more" else if (names.size == 1) names[0] else names.dropLast(1).joinToString(", ") + " and " + names.last()
        val it = if (names.size > 1 || names[0].endsWith("s")) "them" else "it"
        return "The car says something about the $list that Driftwood can't judge yet. Have $it checked"
    }

    /** How long a told note rests: one quiet line, once a week at most. */
    const val WEEK_MS = 7 * 86_400_000L

    /** Whether Home may say it now: [last] is when it did (a clock set back doesn't silence it). */
    fun mayTell(last: Long?, now: Long): Boolean = last == null || now - last >= WEEK_MS || now < last

    /** Home's one line after a start: the worst that was found, else what isn't clear yet, if it is little; null: nothing to say. */
    fun note(r: Result?): String? = r?.found?.firstOrNull()?.found?.substringBefore(". ") ?: r?.unclear?.takeIf { it.size in 1 until NAMED }?.let { "Look at Car health: ${it.first().thing}" }

    /** The same for a service job that is due. */
    fun note(due: ServiceBook.Job): String = "${due.title}: due now"
}
