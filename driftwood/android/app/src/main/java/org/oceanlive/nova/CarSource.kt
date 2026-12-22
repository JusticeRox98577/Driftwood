package org.oceanlive.nova

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.oceanlive.nova.obd.Obd
import org.oceanlive.nova.obd.ObdState
import org.oceanlive.nova.obd.ObdStatus

/** Where the screens' car data comes from. */
enum class Source {
    /** The Nova supervisor (CAN through the Nova link). Only on a box with Nova hardware. */
    NOVA,
    /** Sample data, labelled "Demo car" (Demo.kt). On a head unit with the Car API the real gear is still read, for Reverse only. */
    DEMO,
    /** A Bluetooth OBD adapter in the car's OBD port, read-only (obd/Obd.kt). Only without Nova hardware. */
    OBD,
    /** The head unit Nova runs on, through its Car API (icc/HeadUnit.kt): the Ocean's ICC. Read-only. */
    HEAD_UNIT,
    /**
     * Both at once on the ICC: the head unit and the OBD adapter, merged field by field (CarFeed.kt CarMerger): the head
     * unit's values first, the adapter filling what it lacks. Both read-only. Saved as "both".
     */
    HEAD_UNIT_OBD,
}

/** Whether this source reads the head unit's Car API (alone or with the adapter). */
val Source.readsHeadUnit: Boolean get() = this == Source.HEAD_UNIT || this == Source.HEAD_UNIT_OBD
/** Whether this source keeps the OBD adapter connected (alone or with the head unit). */
val Source.readsObd: Boolean get() = this == Source.OBD || this == Source.HEAD_UNIT_OBD

/**
 * Chooses the car-data source.
 *
 * - Nova hardware present: unchanged. The Nova link feeds the screens; Settings' demo switch can swap in
 *   the demo car. The OBD adapter is never used.
 * - No Nova hardware (an Android head unit, a CarPlay "AI box"): Settings offers Demo car or OBD adapter,
 *   and the choice is remembered (Prefs.source). Until one is chosen it is the demo car, as before.
 * - The Ocean's ICC (the head unit's Car API is there): also the car's own data, and both at once
 *   ([Source.HEAD_UNIT_OBD]: the head unit and the adapter merged field by field, CarFeed.kt). Until one is chosen,
 *   the car's own data, with the adapter as well when one is remembered. "Both" is only the default where nothing is
 *   saved: a driver who chose "OBD adapter" (or the car's own data) keeps that choice, and Settings offers "Both".
 */
object CarSource {
    private val _current = MutableStateFlow(Source.NOVA)
    val current: StateFlow<Source> = _current.asStateFlow()

    /**
     * Pure: which source to use. [saved] is Prefs.source ("demo" / "obd" / "headunit" / "both" / null), [demo] the
     * older demo switch, [obdSaved] whether an OBD adapter is remembered (Prefs.obdAddress). Choices saved before
     * "both" existed keep their meaning.
     */
    fun resolve(hardware: Boolean, saved: String?, demo: Boolean?, headUnit: Boolean = false, box: Boolean = false, obdSaved: Boolean = false): Source = when {
        hardware -> if (demo == true) Source.DEMO else Source.NOVA
        box && saved == null && demo == null -> Source.OBD   // an AI box: real data from an OBD dongle, never made-up numbers
        saved == "both" -> if (headUnit) Source.HEAD_UNIT_OBD else Source.OBD   // no Car API here any more: the adapter alone
        saved == "headunit" && headUnit -> Source.HEAD_UNIT
        saved == "obd" -> Source.OBD
        saved == "demo" -> Source.DEMO
        demo == false -> Source.OBD  // demo switched off on a box without hardware before this choice existed
        // a head unit with the Car API: its own data first, with the adapter as well when one is remembered
        headUnit && saved == null -> if (obdSaved) Source.HEAD_UNIT_OBD else Source.HEAD_UNIT
        else -> Source.DEMO
    }

    /** The sources Settings offers. */
    fun choices(hardware: Boolean, headUnit: Boolean = false): List<Source> = when {
        hardware -> listOf(Source.NOVA, Source.DEMO)
        headUnit -> listOf(Source.HEAD_UNIT, Source.OBD, Source.HEAD_UNIT_OBD, Source.DEMO)
        else -> listOf(Source.DEMO, Source.OBD)
    }

    @Volatile private var initialised = false

    /**
     * Call at start: MainActivity, and also the services that can start Nova's process without it (the floating
     * Nova after the car wakes, NovaService), so the owner's saved source is used from the first frame instead of
     * the NOVA default. Only the first call does anything.
     */
    @Synchronized
    fun init(context: Context) {
        if (initialised) return
        initialised = true
        Obd.init(context)
        // the owner's units for the first screens too (until read, they are only the country's)
        runCatching { org.oceanlive.nova.cluster.ClusterConfig.load(context) }
        val p = Prefs(context)
        apply(context, resolve(Demo.hardwarePresent(context), p.source, p.demo, org.oceanlive.nova.icc.HeadUnit.available(),
            box = Platform.isBox(context), obdSaved = p.obdAddress != null), remember = false)
    }

    /**
     * The supervisor's UART has opened (NovaService). When it turned up after [init] (a slow driver at boot), the screens
     * would stay on the Demo car for the whole drive: work the source out again, and show the real car unless the driver
     * chose Demo.
     */
    fun novaPortOpened(context: Context) {
        if (_current.value == Source.NOVA) return
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            if (!initialised || _current.value == Source.NOVA) return@post
            val p = Prefs(context)
            if (resolve(hardware = true, saved = p.source, demo = p.demo) == Source.NOVA) apply(context, Source.NOVA, remember = false)
        }
    }

    /** Settings: the driver picked a source. OBD is refused on a box with Nova hardware. */
    fun choose(context: Context, source: Source) {
        val hardware = Demo.hardwarePresent(context)
        if (source !in choices(hardware, org.oceanlive.nova.icc.HeadUnit.available())) return
        apply(context, source, remember = true)
    }

    /** Pure: the value saved in Prefs.source for [source] (null: nothing saved, the Nova link). */
    fun savedValue(source: Source): String? = when (source) {
        Source.NOVA -> null
        Source.OBD -> "obd"
        Source.HEAD_UNIT -> "headunit"
        Source.HEAD_UNIT_OBD -> "both"
        Source.DEMO -> "demo"
    }

    /** The readers [apply] switches on and off (a fake in the tests). */
    internal interface Readers {
        fun obdOn(); fun obdOff(); fun headUnitOn(); fun headUnitOff(); fun combined(on: Boolean)
    }

    private fun readers(context: Context) = object : Readers {
        override fun obdOn() = Obd.activate()
        override fun obdOff() = Obd.deactivate()
        override fun headUnitOn() = org.oceanlive.nova.icc.HeadUnit.activate(context)
        override fun headUnitOff() = org.oceanlive.nova.icc.HeadUnit.deactivate()
        override fun combined(on: Boolean) = CarFeed.setCombined(on)
    }

    /**
     * Before the switch: stops the readers [source] doesn't use, and turns the merge on or off. A reader both the old
     * and the new source use keeps running: the adapter stays connected from OBD to Both and back, with its own sleep
     * rules (obd/Obd.kt: SleepPolicy, IdleTimer, three misses; ReconnectPolicy tries again only while the car is awake).
     */
    internal fun switchReaders(source: Source, r: Readers) {
        // Stop the old source before the new one writes to Hub.
        if (!source.readsObd) r.obdOff()
        // (with the Demo car it stays on: only whether the car is in Reverse is used, CarFeed.reverseBehindDemo)
        if (!source.readsHeadUnit && source != Source.DEMO) r.headUnitOff()
        r.combined(source == Source.HEAD_UNIT_OBD)
    }

    /** After the switch: starts the readers [source] uses (starting one that already runs only republishes it). */
    internal fun startReaders(source: Source, r: Readers) {
        if (source.readsObd) r.obdOn()
        if (source.readsHeadUnit || source == Source.DEMO) r.headUnitOn()
    }

    private fun apply(context: Context, source: Source, remember: Boolean) {
        if (remember) {
            val p = Prefs(context)
            savedValue(source)?.let { p.source = it }
            p.demo = source == Source.DEMO
        }
        val r = readers(context)
        switchReaders(source, r)
        _current.value = source
        Demo.set(context, source == Source.DEMO, remember = false)
        startReaders(source, r)
    }

    /** For the screenshot tests. */
    internal fun setForPreview(source: Source) { _current.value = source }

    /**
     * Pure: the label in the top bar. [headUnitUp]: in the "Both" mode, whether the head unit's readings are coming in
     * (CarFeed.from has its gear/speed); [linkUp] is then the merged one.
     */
    fun label(source: Source, linkUp: Boolean, obd: ObdState, headUnitUp: Boolean = linkUp): String = when (source) {
        Source.NOVA -> if (linkUp) "Car connected" else "Not connected"
        Source.DEMO -> "Demo car"
        Source.HEAD_UNIT -> if (linkUp) "Car connected" else "Reading the car"
        Source.HEAD_UNIT_OBD -> when {
            headUnitUp && obd.status == ObdStatus.Live -> "Car + OBD"
            headUnitUp -> "Car connected"
            obd.status == ObdStatus.Live -> "OBD adapter connected"
            else -> "Reading the car"
        }
        Source.OBD -> when {
            obd.status == ObdStatus.Live -> "OBD adapter connected"
            obd.resting -> "Car asleep"
            obd.adapterAddress == null -> "Choose an adapter"
            else -> "Looking for adapter"
        }
    }

    fun name(source: Source) = when (source) {
        Source.NOVA -> "Driftwood hardware"
        Source.DEMO -> "Demo car"
        Source.OBD -> "OBD adapter"
        Source.HEAD_UNIT -> "This car (head unit)"
        Source.HEAD_UNIT_OBD -> "Car + OBD adapter"
    }

    /** The words on Settings' car data choices: plain, for the driver. */
    fun choiceName(source: Source) = when (source) {
        Source.HEAD_UNIT -> "Car's own data"
        Source.OBD -> "OBD adapter"
        Source.HEAD_UNIT_OBD -> "Both (recommended)"
        Source.DEMO -> "Demo car"
        Source.NOVA -> "Driftwood hardware"
    }
}
