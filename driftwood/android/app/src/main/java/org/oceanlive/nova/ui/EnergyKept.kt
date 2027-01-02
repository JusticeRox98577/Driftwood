package org.oceanlive.nova.ui

/** Where Energy stands, for Driftwood's other screen, as [SettingsKept]: CoastPlay closed or opened beside it doesn't lead back to Now (the owner, 2027-01-01). Main thread. */
internal object EnergyKept {
    /** [detail]: the page opened from the tab. */
    data class At(val page: String, val detail: String? = null, val section: BatterySection = BatterySection.Overview, val trips: TripSection = TripSection.Summary, val charge: ChargeView = ChargeView.Main)

    private var root = 0
    private var at: At? = null

    /** What the other screen had open; null: nothing, or it is this very [screen]. */
    fun from(screen: Int): At? = at?.takeIf { root != screen && screen != 0 }
    fun note(screen: Int, page: String, change: At.() -> At) { if (screen == 0) return; at = (at?.takeIf { it.page == page } ?: At(page)).change(); root = screen }
    /** Energy was left for another page. */
    fun forget() { at = null; root = 0 }
}
