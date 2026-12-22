package org.oceanlive.nova.copilot

/**
 * Where each id of one conversation ("c1", "s1", "p1") came from, so navigate_to can't be led somewhere the driver
 * never asked about. An id is good when it was found around the car, or by searching for a place the driver named
 * ([said], [CopilotTools.placeFromDriver]). One found by searching for words only Claude gave (text from map data or a
 * tool result can put it up to that) is not, until the driver names it or picks it by its number. Thread-safe (the
 * tools run in parallel); pure apart from [said].
 */
class CopilotIds(private val said: () -> List<String>) {
    /** [heard]: how much the driver had said when the id was given out (a pick can only come after that). */
    private class Given(val from: String?, val name: String, val number: Int, val heard: Int)
    private val given = HashMap<String, Given>()

    /**
     * [id] goes to Claude as [name], the [number]th of its list. [from]: the place searched for, or null when there was
     * no search (chargers around the car, the running trip's destination). An id must always mean the same place: a
     * good one stays good when it is given out again under the same name (many chargers share one).
     */
    @Synchronized
    fun give(id: String, from: String?, name: String, number: Int) {
        val now = Given(from, name, number, said().size)
        val old = given[id]
        // given out again: what the driver already said about it still counts
        if (old == null || old.name != name || (!good(old) && good(now))) given[id] = now
    }

    /** What to pass on as "from" for ids found with [text]: the search words behind it when [text] is itself an id. */
    @Synchronized
    fun sourceOf(text: String): String? {
        val g = given[text.trim()] ?: return text
        return if (good(g)) null else g.from
    }

    /** Null when navigate_to may go to [id], else the error: "unknown_id" or "not_from_driver". */
    @Synchronized
    fun problem(id: String): String? {
        val g = given[id] ?: return "unknown_id"
        return if (good(g)) null else "not_from_driver"
    }

    private fun good(g: Given): Boolean {
        val from = g.from ?: return true
        val all = said()
        if (CopilotTools.placeFromDriver(from, all)) return true
        val since = all.drop(g.heard)
        return CopilotTools.placeFromDriver(g.name, since) || CopilotTools.picksNumber(g.number, since)
    }
}
