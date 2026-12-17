package org.oceanlive.iccsim.core

import java.io.File

/** A simulated car on the bundled catalog, with a clock the test moves and the log lines it wrote. */
class TestCar(catalog: Catalog = bundled) {
    var now = 1_000_000L
    val logLines = ArrayList<Pair<String, String>>()
    val store = VehicleStore(catalog)
    val sim = CarSim(store) { now }
    val protocol = BridgeProtocol(store, sim) { tag, line -> logLines += tag to line }

    fun cmd(line: String): String = protocol.handle(line)
    fun id(name: String): Int = store.catalog.byName.getValue(name).id
    fun value(name: String): String = store.get(name)!!.text()

    /** Runs the simulation for [ms] in 200 ms steps. */
    fun run(ms: Long) { var left = ms; while (left > 0) { val s = minOf(200L, left); now += s; sim.tick(s); left -= s } }

    companion object {
        val bundledText: String by lazy { File("src/main/assets/catalog.json").readText() }
        val bundled: Catalog by lazy { Catalog.parse(bundledText) }
    }
}
