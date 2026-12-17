package org.oceanlive.iccsim

import android.content.Context
import android.os.Environment
import android.util.Log
import org.oceanlive.iccsim.core.BridgeProtocol
import org.oceanlive.iccsim.core.CarSim
import org.oceanlive.iccsim.core.Catalog
import org.oceanlive.iccsim.core.CommandLog
import org.oceanlive.iccsim.core.VehicleStore
import java.io.File

/** The one simulated car of this process: catalog, values, behaviour, protocol and the command log. */
object SimHub {
    private const val TAG = "IccSim"

    class Car(val catalog: Catalog, val source: String) {
        val store = VehicleStore(catalog)
        val sim = CarSim(store) { android.os.SystemClock.elapsedRealtime() }
        val protocol = BridgeProtocol(store, sim) { tag, line -> Log.i(tag, line) }
        val log = CommandLog()
    }

    @Volatile private var car: Car? = null

    fun get(context: Context): Car = car ?: synchronized(this) { car ?: load(context).also { car = it } }

    /**
     * The catalog: /sdcard/icc-sim/catalog.json, else the app's own external files folder
     * (/sdcard/Android/data/org.oceanlive.iccsim/files/catalog.json, no permission needed), else the bundled one.
     * A broken override is logged and the next source is used.
     */
    private fun load(context: Context): Car {
        val candidates = listOfNotNull(
            File(Environment.getExternalStorageDirectory(), "icc-sim/catalog.json"),
            context.getExternalFilesDir(null)?.let { File(it, "catalog.json") },
        )
        for (f in candidates) {
            val text = runCatching { if (f.isFile) f.readText() else null }.getOrNull() ?: continue
            runCatching { Catalog.parse(text) }
                .onSuccess { Log.i(TAG, "catalog: ${it.props.size} properties from $f"); return Car(it, f.path) }
                .onFailure { Log.w(TAG, "catalog $f not used: ${it.message}") }
        }
        val bundled = context.assets.open("catalog.json").bufferedReader().use { it.readText() }
        val c = Catalog.parse(bundled)
        Log.i(TAG, "catalog: ${c.props.size} properties (bundled)")
        return Car(c, "bundled")
    }
}
