package org.oceanlive.nova.icc

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.storage.StorageManager
import java.io.File
import java.lang.reflect.Method
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Car Probe: what an ordinary app can learn about the car from the head unit it runs on (built for the
 * Fisker Ocean's ICC, Android 8 with the Android Automotive Car API). Read-only: it lists and reads
 * vehicle properties, it never sets one.
 *
 * The Car API (android.car) is not in the public SDK and changed a lot between Android 8 and 10, so
 * everything here goes through reflection and every step reports its own failure instead of stopping.
 *
 * The report covers: the build and `getprop`, the Car API (every manager, every property it lists and
 * the value or the error when reading it, sensors on Android 8, car info), the system services, USB
 * devices, installed packages, and which components of the car makers' packages other apps can reach.
 * It is shown on screen and written to files the user can copy off (see [save]).
 */
object CarProbe {

    /** Car API managers tried by name: Android 8 to 13 names, plus the ones car makers often add. */
    private val MANAGERS = listOf(
        "property", "sensor", "hvac", "cabin", "vendor_extension", "info", "power", "audio",
        "navigation_status", "projection", "app_focus", "package", "diagnostic", "drivingstate",
        "uxrestriction", "bluetooth", "storage_monitoring", "configuration", "cluster_service",
        "car_media", "car_user_service", "car_watchdog", "occupant_awareness", "vms_subscriber",
        "car_input", "car_activity_service", "car_evs_service", "car_telemetry_service",
    )

    /** Packages whose reachable components are listed in detail. */
    private val VENDOR = Regex("fisker|harman|tomtom|manstep|autokit|vehicle|\\.car\\.|android\\.car|engineer|diag|ecarx|cerence|amazon|nuance", RegexOption.IGNORE_CASE)

    fun run(context: Context, progress: (String) -> Unit): String {
        val out = StringBuilder()
        fun section(title: String, body: () -> Unit) {
            progress(title)
            out.append("\n==================== ").append(title).append(" ====================\n")
            try { body() } catch (t: Throwable) { out.append("  (failed: ").append(err(t)).append(")\n") }
        }
        out.append("Nova Car Probe report ").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())).append('\n')

        section("Device") {
            out.append("  Android ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
            out.append("  ").append(Build.MANUFACTURER).append(" / ").append(Build.BRAND).append(" / ").append(Build.MODEL)
                .append(" / device ").append(Build.DEVICE).append(" / board ").append(Build.BOARD).append(" / hardware ").append(Build.HARDWARE).append('\n')
            out.append("  fingerprint ").append(Build.FINGERPRINT).append('\n')
            out.append("  ABIs ").append(Build.SUPPORTED_ABIS.joinToString()).append('\n')
            out.append("  car feature: ").append(context.packageManager.hasSystemFeature("android.hardware.type.automotive")).append('\n')
        }
        section("Boot lock") { out.append(BootState.format(BootState.read()).prependIndent("  ")).append('\n') }
        // The VIN and the ECU serials stay out of reports (they leave the car when the report is uploaded; [redact]
        // cuts what gets past this).
        section("getprop") {
            out.append(shell("getprop").lines().joinToString("\n") { l ->
                if (Regex("vin|serial|f18c|f190|ecu\\.serialno", RegexOption.IGNORE_CASE).containsMatchIn(l.substringBefore("]:")))
                    l.replace(Regex("\\]: \\[(.*)\\]$")) { m -> "]: [" + (if (m.groupValues[1].length > 4) "…" + m.groupValues[1].takeLast(4) else m.groupValues[1]) + "]" }
                else l
            }).append('\n')
        }
        section("Car API") { carApi(context, out) }
        section("System services") {
            val sm = Class.forName("android.os.ServiceManager")
            @Suppress("UNCHECKED_CAST")
            val names = sm.getMethod("listServices").invoke(null) as Array<String>
            out.append("  ").append(names.size).append(" services\n")
            names.sorted().forEach { out.append("  ").append(it).append('\n') }
        }
        section("Displays") {
            val dm = context.getSystemService(android.hardware.display.DisplayManager::class.java)
            dm?.displays?.forEach { d ->
                @Suppress("DEPRECATION") val size = android.graphics.Point().also { d.getRealSize(it) }
                out.append("  #").append(d.displayId).append(" \"").append(d.name).append("\" ").append(size.x).append('x').append(size.y)
                    .append(" flags 0x").append(Integer.toHexString(d.flags)).append('\n')
            }
        }
        section("USB devices") {
            val usb = context.getSystemService(UsbManager::class.java)
            val list = usb?.deviceList?.values.orEmpty()
            if (list.isEmpty()) out.append("  none\n")
            list.forEach { d ->
                out.append("  ").append(d.deviceName).append(String.format(Locale.US, "  %04X:%04X", d.vendorId, d.productId))
                    .append("  class ").append(d.deviceClass).append("  interfaces ").append(d.interfaceCount)
                    .append("  ").append(runCatching { d.manufacturerName + " / " + d.productName }.getOrDefault("")).append('\n')
            }
        }
        section("Packages") { packages(context, out) }
        return out.toString()
    }

    // ---------------------------------------------------------------- Car API

    private fun carApi(context: Context, out: StringBuilder) {
        val carClass = try { Class.forName("android.car.Car") } catch (t: Throwable) {
            out.append("  android.car.Car is not available to apps here (").append(err(t)).append(")\n"); return
        }
        out.append("  android.car.Car found\n")
        val car = connect(context, carClass, out) ?: return
        val getManager = carClass.getMethod("getCarManager", String::class.java)
        for (name in MANAGERS) {
            val m = try { getManager.invoke(car, name) } catch (t: Throwable) {
                out.append("\n  [").append(name).append("] ").append(err(t)).append('\n'); continue
            } ?: continue
            out.append("\n  [").append(name).append("] ").append(m.javaClass.name).append('\n')
            out.append("    methods: ").append(publicMethods(m).joinToString { it.name }.ifEmpty { "-" }).append('\n')
            try { properties(m, out) } catch (t: Throwable) { out.append("    properties: ").append(err(t)).append('\n') }
            if (name == "sensor") try { sensors(m, out) } catch (t: Throwable) { out.append("    sensors: ").append(err(t)).append('\n') }
            if (name == "info") try { getters(m, out) } catch (t: Throwable) { out.append("    info: ").append(err(t)).append('\n') }
        }
        runCatching { carClass.getMethod("disconnect").invoke(car) }
    }

    /** Car.createCar(Context) on Android 10+, else createCar(Context, ServiceConnection) + connect(). */
    private fun connect(context: Context, carClass: Class<*>, out: StringBuilder): Any? {
        try {
            val car = carClass.getMethod("createCar", Context::class.java).invoke(null, context)
            if (car != null) { out.append("  connected (createCar(Context))\n"); return car }
        } catch (_: NoSuchMethodException) {
        } catch (t: Throwable) { out.append("  createCar(Context): ").append(err(t)).append('\n') }

        val latch = CountDownLatch(1)
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) = latch.countDown()
            override fun onServiceDisconnected(name: ComponentName?) {}
        }
        return try {
            val car = carClass.getMethod("createCar", Context::class.java, ServiceConnection::class.java).invoke(null, context, conn)
            // connect() must be called on a thread with a Looper; the callback arrives on the main thread.
            Handler(Looper.getMainLooper()).post { runCatching { carClass.getMethod("connect").invoke(car) } }
            if (latch.await(8, TimeUnit.SECONDS)) { out.append("  connected (createCar + connect)\n"); car }
            else {
                // let go of it: a service that answers later would otherwise stay bound until Driftwood ends
                Handler(Looper.getMainLooper()).post { runCatching { carClass.getMethod("disconnect").invoke(car) } }
                out.append("  no connection to the car service within 8 s\n"); null
            }
        } catch (t: Throwable) { out.append("  createCar: ").append(err(t)).append('\n'); null }
    }

    /** Lists a manager's properties (getPropertyList / getProperties) and reads each one. */
    private fun properties(m: Any, out: StringBuilder) {
        val lister = listOf("getPropertyList", "getProperties").firstNotNullOfOrNull { n ->
            m.javaClass.methods.firstOrNull { it.name == n && it.parameterTypes.isEmpty() }
        } ?: return
        val configs = (lister.invoke(m) as? Collection<*>).orEmpty()
        out.append("    ").append(configs.size).append(" properties listed\n")
        for (c in configs) {
            if (c == null) continue
            val id = call(c, "getPropertyId") as? Int ?: continue
            val type = call(c, "getPropertyType") as? Class<*>
            val areas = (call(c, "getAreaIds") as? IntArray)?.toList()
                ?: (call(c, "getAreaCount") as? Int)?.let { n -> (0 until n).map { call(c, "getAreaId", it) as? Int ?: 0 } }
                ?: listOf(0)
            val access = call(c, "getAccess")
            out.append("    0x").append(Integer.toHexString(id)).append(' ').append(propName(id))
                .append("  type ").append(type?.simpleName ?: "?").append("  areas ").append(areas.joinToString(",") { "0x" + Integer.toHexString(it) })
            if (access != null) out.append("  access ").append(access)
            out.append('\n')
            for (area in areas.ifEmpty { listOf(0) }.take(8)) {
                out.append("        area 0x").append(Integer.toHexString(area)).append(" = ").append(read(m, type, id, area)).append('\n')
            }
        }
    }

    /** Reads one property with whichever getter the manager has; returns the value or the error. */
    private fun read(m: Any, type: Class<*>?, id: Int, area: Int): String {
        val ms = m.javaClass.methods
        fun attempt(f: () -> Any?): String? = try { show(f()) } catch (t: Throwable) { "ERROR " + err(t) }
        ms.firstOrNull { it.name == "getProperty" && it.parameterTypes.contentEquals(arrayOf(Class::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)) }
            ?.let { g -> return attempt { unwrap(g.invoke(m, type ?: Any::class.java, id, area)) }!! }
        ms.firstOrNull { it.name == "getProperty" && it.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)) }
            ?.let { g -> return attempt { unwrap(g.invoke(m, id, area)) }!! }
        if (area == 0) ms.firstOrNull { it.name == "getGlobalProperty" && it.parameterTypes.size == 2 }
            ?.let { g -> return attempt { g.invoke(m, type ?: Any::class.java, id) }!! }
        val byType = when (type) {
            java.lang.Integer::class.java, Int::class.javaPrimitiveType -> "getIntProperty"
            java.lang.Float::class.java, Float::class.javaPrimitiveType -> "getFloatProperty"
            java.lang.Boolean::class.java, Boolean::class.javaPrimitiveType -> "getBooleanProperty"
            else -> null
        }
        byType?.let { n -> ms.firstOrNull { it.name == n && it.parameterTypes.size == 2 } }
            ?.let { g -> return attempt { g.invoke(m, id, area) }!! }
        return "(no getter for this type)"
    }

    /** Android 8: CarSensorManager.getSupportedSensors() and the latest event of each. */
    private fun sensors(m: Any, out: StringBuilder) {
        val types = m.javaClass.getMethod("getSupportedSensors").invoke(m) as IntArray
        out.append("    supported sensors: ").append(types.joinToString()).append('\n')
        val latest = m.javaClass.methods.firstOrNull { it.name == "getLatestSensorEvent" } ?: return
        for (t in types) {
            val v = try { show(latest.invoke(m, t)) } catch (e: Throwable) { "ERROR " + err(e) }
            out.append("      sensor ").append(t).append(" = ").append(v).append('\n')
        }
    }

    /** CarInfoManager: every getter without arguments (the vehicle ID is shortened). */
    private fun getters(m: Any, out: StringBuilder) {
        for (g in publicMethods(m).filter { it.parameterTypes.isEmpty() && (it.name.startsWith("get") || it.name.startsWith("is")) }) {
            var v = try { show(g.invoke(m)) } catch (t: Throwable) { "ERROR " + err(t) }
            if (g.name.contains("VehicleId", true) || g.name.contains("Vin", true)) v = if (v.length > 4) "…" + v.takeLast(4) else v
            out.append("    ").append(g.name).append(" = ").append(v).append('\n')
        }
    }

    // ---------------------------------------------------------------- packages

    private fun packages(context: Context, out: StringBuilder) {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val all = pm.getInstalledPackages(0).sortedBy { it.packageName }
        out.append("  ").append(all.size).append(" packages\n")
        all.forEach { p -> out.append("  ").append(p.packageName).append("  ").append(p.versionName ?: "").append(if (isSystem(p)) "  [system]" else "").append('\n') }

        out.append("\n  Components of car-maker packages that any app may start or bind (exported, no permission):\n")
        @Suppress("DEPRECATION")
        val flags = PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or PackageManager.GET_PROVIDERS or PackageManager.GET_RECEIVERS
        for (p in all.filter { VENDOR.containsMatchIn(it.packageName) }) {
            val info = try { pm.getPackageInfo(p.packageName, flags) } catch (t: Throwable) { continue }
            val lines = mutableListOf<String>()
            info.activities?.filter { it.exported }?.forEach { lines += "activity  ${it.name}${perm(it.permission)}" }
            info.services?.filter { it.exported }?.forEach { lines += "service   ${it.name}${perm(it.permission)}" }
            info.providers?.filter { it.exported }?.forEach { lines += "provider  ${it.name} (${it.authority})${perm(it.readPermission ?: it.writePermission)}" }
            info.receivers?.filter { it.exported }?.forEach { lines += "receiver  ${it.name}${perm(it.permission)}" }
            if (lines.isEmpty()) continue
            out.append("  ").append(p.packageName).append('\n')
            lines.forEach { out.append("    ").append(it).append('\n') }
        }
    }

    private fun perm(p: String?) = if (p == null) "   <- OPEN" else "   (needs $p)"
    private fun isSystem(p: PackageInfo) = (p.applicationInfo?.flags ?: 0) and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0

    // ---------------------------------------------------------------- permissions and saving

    /** The car permissions this app asks for that Android lets a normal app have, not granted yet. */
    fun missingRuntimePermissions(context: Context): Array<String> {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val asked = pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
        return asked.filter { p ->
            (p.startsWith("android.car.permission.") || p.endsWith("EXTERNAL_STORAGE")) &&
                context.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED &&
                runCatching { pm.getPermissionInfo(p, 0).protectionLevel and PermissionInfo.PROTECTION_MASK_BASE == PermissionInfo.PROTECTION_DANGEROUS }.getOrDefault(false)
        }.toTypedArray()
    }

    private val MAC = Regex("""\b(?:[0-9A-Fa-f]{2}[:-]){5}([0-9A-Fa-f]{2})\b""")
    private val SERIAL = Regex("""(?i)(serial(?:[_ ]?(?:no|number|num))?["'\]]*\s*[:=]\s*["'\[]*)([A-Za-z0-9-]{5,})""")

    /**
     * Pure: a report without what identifies this car: VINs ([FeatureCheck.redactVin]) and serial numbers cut to their
     * last 4 characters, network hardware addresses to their last 2. Every report goes through it on its way out
     * ([save], [upload]), whoever wrote it.
     */
    fun redact(report: String): String = FeatureCheck.redactVin(report)
        .replace(MAC) { "…" + it.groupValues[1] }
        .replace(SERIAL) { it.groupValues[1] + "…" + it.groupValues[2].takeLast(4) }

    /** Writes the report ([redact]ed) everywhere it might be reachable; returns where it worked or why not. */
    fun save(context: Context, fullReport: String): List<String> {
        val report = redact(fullReport)
        val name = "nova-carprobe-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".txt"
        val dirs = mutableListOf<File>()
        @Suppress("DEPRECATION")
        dirs += Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        context.getExternalFilesDirs(null).filterNotNull().forEach { dirs += it }
        runCatching {
            val sm = context.getSystemService(StorageManager::class.java)
            for (v in sm.storageVolumes) {
                val f = runCatching { v.javaClass.getMethod("getPathFile").invoke(v) as File }.getOrNull()
                    ?: runCatching { File(v.javaClass.getMethod("getPath").invoke(v) as String) }.getOrNull()
                if (f != null && v.isRemovable) dirs += f
            }
        }
        return dirs.distinct().map { d ->
            try { d.mkdirs(); File(d, name).writeText(report); "saved: " + File(d, name).path }
            catch (t: Throwable) { "not saved in ${d.path}: ${t.javaClass.simpleName}" }
        }
    }

    /** Sends the report ([redact]ed) to hardware.oceanlive.org (POST /api/box/probe), for head units nobody can copy
     *  files off. Returns the report's ID on the server, or the reason it failed. Blocking. */
    fun upload(report: String): String = try {
        val c = java.net.URL(org.oceanlive.nova.BoxApi.BASE + "/api/box/probe").openConnection() as java.net.HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
        val body = redact(report).toByteArray(Charsets.UTF_8)
        c.setFixedLengthStreamingMode(body.size)
        c.outputStream.use { it.write(body) }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
        if (code == 200) "Uploaded: " + (Regex("\"id\":\"([^\"]+)\"").find(text)?.groupValues?.get(1) ?: "ok")
        else "Upload failed: HTTP $code $text"
    } catch (t: Throwable) { "Upload failed: " + err(t) }

    // ---------------------------------------------------------------- helpers

    private fun shell(cmd: String): String = try {
        val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
        // read on its own thread, so a command that hangs is given up on (and ended) after 10 s
        val text = java.util.concurrent.FutureTask { p.inputStream.bufferedReader().readText() }
        Thread(text, "carprobe-shell").apply { isDaemon = true }.start()
        try { text.get(10, TimeUnit.SECONDS) }
        catch (_: java.util.concurrent.TimeoutException) { "  ($cmd didn't finish within 10 s)\n" }
        finally { p.destroyForcibly() }
    } catch (t: Throwable) { "  (" + err(t) + ")\n" }

    private fun publicMethods(o: Any): List<Method> =
        o.javaClass.methods.filter { it.declaringClass != Any::class.java }.sortedBy { it.name }

    private fun call(o: Any, name: String, vararg args: Any): Any? = try {
        o.javaClass.methods.first { it.name == name && it.parameterTypes.size == args.size }.invoke(o, *args)
    } catch (t: Throwable) { null }

    /** CarPropertyValue -> its value; anything else unchanged. */
    private fun unwrap(v: Any?): Any? = if (v != null && v.javaClass.name.endsWith("CarPropertyValue")) call(v, "getValue") else v

    private fun show(v: Any?): String = when (v) {
        null -> "null"
        is IntArray -> v.joinToString(prefix = "[", postfix = "]")
        is FloatArray -> v.joinToString(prefix = "[", postfix = "]")
        is LongArray -> v.joinToString(prefix = "[", postfix = "]")
        is ByteArray -> v.joinToString("", prefix = "bytes ") { String.format("%02x", it) }
        is Array<*> -> v.joinToString(prefix = "[", postfix = "]") { show(it) }
        else -> if (v.javaClass.name.startsWith("android.car")) fields(v) else v.toString()
    }

    /** Public fields of a Car API object (sensor events keep their values in fields). */
    private fun fields(v: Any): String {
        val fs = v.javaClass.fields.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
        if (fs.isEmpty()) return v.toString()
        return fs.joinToString(prefix = "{", postfix = "}") { f -> f.name + "=" + runCatching { show(f.get(v)) }.getOrDefault("?") }
    }

    private fun err(t: Throwable): String {
        val c = if (t is java.lang.reflect.InvocationTargetException && t.targetException != null) t.targetException else t
        return c.javaClass.simpleName + (c.message?.let { ": " + it.take(200) } ?: "")
    }

    /** Names of the standard VHAL properties (Android 8-13), so the report is readable. */
    private fun propName(id: Int): String = runCatching {
        val cls = Class.forName("android.car.VehiclePropertyIds")
        cls.fields.firstOrNull { it.type == Int::class.javaPrimitiveType && it.getInt(null) == id }?.name
    }.getOrNull() ?: runCatching {
        val cls = Class.forName("android.hardware.automotive.vehicle.V2_0.VehicleProperty")
        cls.fields.firstOrNull { it.type == Int::class.javaPrimitiveType && it.getInt(null) == id }?.name
    }.getOrNull() ?: if ((id and 0x20000000) != 0) "(vendor)" else ""
}
