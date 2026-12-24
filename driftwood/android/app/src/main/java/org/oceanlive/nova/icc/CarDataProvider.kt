package org.oceanlive.nova.icc

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.CarKeys

/**
 * Car data for CoastPlay, read-only: what Nova already reads on this car (the ICC's car service and Fisker's log, or
 * Nova's own hardware), so CoastPlay doesn't need CAN or the log itself.
 *
 *   content://org.oceanlive.nova.cardata/now  ->  rows (key TEXT, value REAL): only the keys in [KEYS] that are known
 *   now, plus "age_ms" (how old the newest reading is; -1 when nothing has arrived yet) and "demo" (1 while Nova's demo
 *   drive is feeding made-up values: never use those for anything that matters).
 *
 * Poll it (once a second is plenty); there is no change notification. Only CoastPlay may read it: the calling app must
 * be one of CoastPlay's packages AND signed with its maintainer's certificate (CoastPlayInstall.MAINTAINER_CERT);
 * anything else gets a SecurityException. Nothing can be written.
 */
class CarDataProvider : ContentProvider() {
    override fun onCreate() = true
    @Volatile private var carStarted = false

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        val ctx = context ?: throw SecurityException("no context")
        if (!allowed(ctx.packageManager, Binder.getCallingUid())) throw SecurityException("Driftwood's car data is for CoastPlay only")
        if (uri.pathSegments.firstOrNull() != "now") throw IllegalArgumentException("unknown path: $uri")
        // Driftwood's process can be started by this read alone (after an update or a kill, before anything else of
        // Driftwood runs): start the car readers then, so drive_state comes back without the owner opening Driftwood.
        // On the main thread like every other start (CarSource.init does something only the first time).
        if (!carStarted) { carStarted = true; android.os.Handler(android.os.Looper.getMainLooper()).post { org.oceanlive.nova.CarSource.init(ctx) } }
        val c = MatrixCursor(arrayOf("key", "value"))
        for ((k, v) in rows(Hub.signals.value, Hub.signalsAt, System.currentTimeMillis(), org.oceanlive.nova.Demo.on.value)) {
            c.addRow(arrayOf<Any>(k, v))
        }
        // Nova's own version, so CoastPilot can show "Nova 51 -> 52" (UpdateBridge). Unlike the rows above these are
        // not numbers: nova_version_code is an integer, nova_version_name and nova_update_target are text (getString).
        val (vc, vn) = UpdateBridge.ownVersion(ctx)
        c.addRow(arrayOf<Any>("nova_version_code", vc))
        c.addRow(arrayOf<Any>("nova_version_name", vn))
        c.addRow(arrayOf<Any>("nova_update_target", UpdateBridge.target(ctx)))
        return c
    }

    override fun getType(uri: Uri) = "vnd.android.cursor.dir/vnd.org.oceanlive.nova.cardata"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("read-only")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int =
        throw UnsupportedOperationException("read-only")
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = throw UnsupportedOperationException("read-only")

    companion object {
        const val AUTHORITY = "org.oceanlive.nova.cardata"

        /** What CoastPlay may read: driving state and the battery. Units as in CarKeys / HeadUnit. */
        // Every car value Nova knows, read-only. A key is only in the answer while Nova has a value for it, so a reader
        // checks for presence instead of assuming a source. On the ICC alone today: battery, range, power, charging,
        // odometer, drive state, outside temperature (head unit + OBD) and cruise (Fisker's log; event names still being
        // confirmed). Doors, drive mode, tyres, lock and the telltales arrive with a source (Nova hardware's CAN
        // listener, or OBD body-controller values once mapped). Speed, gear and ignition: Android's car service.
        val KEYS = listOf(
            CarKeys.SOC, CarKeys.RANGE_KM, CarKeys.RANGE_ESTIMATED, CarKeys.POWER_KW, CarKeys.CHARGING,
            CarKeys.ODOMETER_KM, CarKeys.DRIVE_STATE, CarKeys.OUTSIDE_C, CarKeys.LOCKED, CarKeys.HV_TEMP,
            HeadUnit.ENERGY_KWH, HeadUnit.HV_VOLTS,
            // body
            CarKeys.DOOR_OPEN, CarKeys.DRIVE_MODE,
            CarKeys.TIRE_FL, CarKeys.TIRE_FR, CarKeys.TIRE_RL, CarKeys.TIRE_RR,
            // the car's own adaptive cruise (shown, never commanded)
            CarKeys.CRUISE_STATE, CarKeys.CRUISE_SET_KMH, CarKeys.CRUISE_GAP, CarKeys.LEAD_SEEN, CarKeys.LEAD_DISTANCE_M,
            // warning and indicator lights, 1 = on
            CarKeys.TT_BRAKE, CarKeys.TT_ABS, CarKeys.TT_AIRBAG, CarKeys.TT_SEAT_BELT, CarKeys.TT_ESC, CarKeys.TT_STEERING,
            CarKeys.TT_POWERTRAIN, CarKeys.TT_REDUCED_POWER, CarKeys.TT_12V, CarKeys.TT_LOW_SOC, CarKeys.TT_TURN_LEFT,
            CarKeys.TT_TURN_RIGHT, CarKeys.TT_HAZARD, CarKeys.TT_HIGH_BEAM, CarKeys.TT_TPMS, CarKeys.TT_AUTO_HIGH_BEAM,
            CarKeys.TT_EARTH_MODE, CarKeys.TT_CRUISE, CarKeys.TT_LANE_KEEP, CarKeys.TT_AUTO_HOLD, CarKeys.TT_CHARGE_PORT,
            CarKeys.TT_FROST,
        ).distinct()

        /** Pure: the rows to return: the known [KEYS] from [signals], the age of the data and the demo flag. */
        fun rows(signals: Map<String, Double>, at: Long, now: Long, demo: Boolean): List<Pair<String, Double>> =
            KEYS.mapNotNull { k -> signals[k]?.takeIf { !it.isNaN() }?.let { k to it } } +
                ("age_ms" to (if (at > 0) (now - at).coerceAtLeast(0).toDouble() else -1.0)) +
                ("demo" to if (demo) 1.0 else 0.0)

        /** Pure: whether a caller with these packages and certificate digests may read. */
        fun allowedOf(packages: List<String>, certsOf: (String) -> List<String>): Boolean =
            packages.any { p -> p in CoastPlaySwap.PACKAGES && certsOf(p) == listOf(CoastPlayInstall.MAINTAINER_CERT) }

        /** Whether the app with this uid is CoastPlay signed with its maintainer's certificate (also UpdateBridge). */
        fun allowedUid(pm: PackageManager, uid: Int): Boolean = allowed(pm, uid)

        /** Whether the app with this uid passes [rule] (its packages, and their certificate digests): SettingsProvider's write check. */
        fun allowedUidBy(pm: PackageManager, uid: Int, rule: (List<String>, (String) -> List<String>) -> Boolean): Boolean =
            allowed(pm, uid, rule)

        private fun allowed(pm: PackageManager, uid: Int, rule: (List<String>, (String) -> List<String>) -> Boolean = ::allowedOf): Boolean {
            val pkgs = pm.getPackagesForUid(uid)?.toList().orEmpty()
            return rule(pkgs) { p -> certsOf(pm, p) }
        }

        /** The digests of the certificates [p] is signed with (none when it isn't installed). */
        @Suppress("DEPRECATION")
        fun certsOf(pm: PackageManager, p: String): List<String> =
            runCatching { pm.getPackageInfo(p, PackageManager.GET_SIGNATURES).signatures?.map { CoastPlayInstall.certSha256(it.toByteArray()) } }
                .getOrNull().orEmpty()
    }
}
