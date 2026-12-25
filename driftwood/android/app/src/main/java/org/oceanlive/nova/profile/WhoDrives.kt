package org.oceanlive.nova.profile

/**
 * Who gets in, by the phone that connects or the key the car reports, once per start and only before the car moves. Pure
 * (WhoDrivesTest); Profiles.kt asks it every [LOOK_MS] for the first minute.
 *
 * Only what is sure counts. One known phone, or a key that is one driver's: that driver. Two known phones, or a phone and a
 * key that belong to two people: "Who's driving?" as ever. A phone nobody chose says nothing.
 */
object WhoDrives {
    /** A driver as the car can know them: the phone's address, the key's number; null: not chosen. */
    data class Driver(val id: String, val phone: String? = null, val key: Int? = null)

    enum class By { PHONE, KEY }

    sealed interface Next {
        /** Look again. */
        data object Wait : Next
        /** Nobody can be sure: the question, if the drivers want it. */
        data object Ask : Next
        /** Too late: the car moves, or nothing came in a minute. */
        data object Over : Next
        data class Known(val id: String, val by: By) : Next
    }

    const val LOOK_MS = 2_000L
    /** Nothing came so far: "Who's driving?" shows, and a phone may still answer it until [OVER_MS]. */
    const val ASK_MS = 20_000L
    const val OVER_MS = 60_000L
    /** With more than one phone known, a second one may be connecting right after the first. */
    const val SECOND_MS = 6_000L
    /** The key is read at once, a phone takes a moment to connect: it may be someone else's. */
    const val PHONES_MS = 15_000L

    /** Whether there is anything to look for at all; without it nothing is read, and the question comes at once. */
    fun looks(drivers: List<Driver>): Boolean = drivers.any { it.phone != null || it.key != null }

    /**
     * Whether a screen that comes on again means that somebody gets in. Not while people camp in the car or the dog waits in it:
     * a climate somebody saved for driving must not replace theirs in the night.
     */
    fun getsIn(camping: Boolean, dog: Boolean): Boolean = !camping && !dog

    /**
     * Whether the head unit itself had slept while its screen was dark for [darkMs], of which it ran for [upMs]: then the car was
     * off. With somebody in it only the screen goes dark, and that is no new start.
     */
    fun slept(darkMs: Long, upMs: Long): Boolean = darkMs - upMs >= SLEPT_MS
    private const val SLEPT_MS = 60_000L

    /**
     * [phones]: the addresses that are connected, [key]: the one the car reports (null: not read), [since]: ms since the start,
     * [first]: when the first known phone was seen (null: none yet), [moving]: the car is known to drive.
     */
    fun next(drivers: List<Driver>, phones: Set<String>, key: Int?, since: Long, first: Long?, moving: Boolean): Next {
        if (moving) return Next.Over
        val byPhone = drivers.filter { it.phone != null && it.phone in phones }
        // a key two drivers share says nothing about either
        val byKey = drivers.filter { key != null && it.key == key }.singleOrNull()
        val phone = byPhone.firstOrNull()
        return when {
            byPhone.size > 1 -> Next.Ask
            phone != null && byKey != null && byKey.id != phone.id -> Next.Ask
            phone != null -> if (drivers.count { it.phone != null } > 1 && since - (first ?: since) < SECOND_MS) Next.Wait else Next.Known(phone.id, By.PHONE)
            byKey != null -> if (drivers.any { it.phone != null } && since < PHONES_MS) Next.Wait else Next.Known(byKey.id, By.KEY)
            since >= OVER_MS -> Next.Over
            else -> Next.Wait
        }
    }

    /** [drivers] with [phone] given to [id] (null: taken away): one phone is one driver's, so it leaves the others. */
    fun givePhone(profiles: List<Profile>, id: String, phone: String?, name: String?): List<Profile> = profiles.map { p ->
        when {
            p.id == id -> p.copy(phone = phone, phoneName = name.takeIf { phone != null })
            phone != null && p.phone == phone -> p.copy(phone = null, phoneName = null)
            else -> p
        }
    }
}
