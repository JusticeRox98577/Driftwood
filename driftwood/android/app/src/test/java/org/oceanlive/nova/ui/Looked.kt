package org.oceanlive.nova.ui

import app.cash.paparazzi.HtmlReportWriter
import app.cash.paparazzi.SnapshotHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * Looks at the pictures a test draws (they are kept in Paparazzi's report as always). Java's image classes aren't there
 * for an Android test to compile against, so the picture is read by its methods' names.
 */
internal class Looked {
    class Shot(val w: Int, val h: Int, private val px: IntArray) {
        operator fun get(x: Int, y: Int) = px[y * w + x]
    }

    var last: Shot? = null
        private set

    val handler: SnapshotHandler by lazy {
        val real = HtmlReportWriter()
        proxy(SnapshotHandler::class.java) { m, args ->
            val got = call(m, real, args)
            if (m.name != "newFrameHandler") got else proxy(SnapshotHandler.FrameHandler::class.java) { f, a -> if (f.name == "handle") read(a[0]!!); call(f, got!!, a) }
        }
    }

    private fun read(image: Any) {
        fun int(name: String) = image.javaClass.getMethod(name).invoke(image) as Int
        val w = int("getWidth"); val h = int("getHeight"); val i = Int::class.javaPrimitiveType
        val rgb = image.javaClass.getMethod("getRGB", i, i, i, i, IntArray::class.java, i, i)
        last = Shot(w, h, rgb.invoke(image, 0, 0, w, h, null, 0, w) as IntArray)
    }

    private fun call(m: Method, on: Any, args: Array<Any?>): Any? = try { m.isAccessible = true; m.invoke(on, *args) } catch (e: InvocationTargetException) { throw e.targetException }

    @Suppress("UNCHECKED_CAST")
    private fun <T> proxy(type: Class<T>, act: (Method, Array<Any?>) -> Any?): T =
        Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, m, args -> act(m, (args ?: emptyArray<Any?>()) as Array<Any?>) } as T
}

/** How full a part of a picture is: words, icons, keys and pictures count, the look's own plain surfaces don't. */
internal object Fullness {
    /** [end]: how far down the lowest thing reaches, as a part of the height; [gap]: the tallest empty stretch above it, in dp. */
    data class Of(val end: Float, val gap: Float)

    fun of(s: Looked.Shot, box: FrameBox, density: Float, surfaces: List<Int>): Of {
        val x0 = (box.x * density).toInt(); val x1 = (box.right * density).toInt(); val y0 = (box.y * density).toInt(); val y1 = (box.bottom * density).toInt().coerceAtMost(s.h)
        fun plain(p: Int) = surfaces.any { q -> (0..16 step 8).all { kotlin.math.abs((p shr it and 0xFF) - (q shr it and 0xFF)) <= 9 } }
        var last = y0; var gap = 0
        for (y in y0 until y1) {
            var n = 0; var x = x0
            while (x < x1 && n < 2) { if (!plain(s[x, y])) n++; x += 2 }
            if (n >= 2) { gap = maxOf(gap, y - last); last = y }
        }
        return Of((last - y0) / (y1 - y0).toFloat(), gap / density)
    }
}

/** A context whose settings files are kept in memory, for the pages that read theirs. */
internal class KeptSettings(base: android.content.Context) : android.content.ContextWrapper(base) {
    private val files = HashMap<String, Kept>()
    override fun getApplicationContext(): android.content.Context = this
    /** What a page writes goes to a folder that is thrown away, never into the source tree. */
    private val dir by lazy { java.nio.file.Files.createTempDirectory("driftwood-test").toFile().apply { deleteOnExit() } }
    override fun getFilesDir(): java.io.File = dir
    override fun getCacheDir(): java.io.File = dir
    override fun getSharedPreferences(name: String?, mode: Int): android.content.SharedPreferences = files.getOrPut(name.orEmpty()) { Kept() }

    private class Kept : android.content.SharedPreferences {
        private val m = HashMap<String, Any?>()
        override fun getAll(): Map<String, *> = HashMap(m)
        @Suppress("UNCHECKED_CAST") private fun <T> get(k: String?, d: T): T = if (m.containsKey(k)) m[k] as T else d
        override fun getString(k: String?, d: String?) = get(k, d)
        override fun getStringSet(k: String?, d: MutableSet<String>?) = get(k, d)
        override fun getInt(k: String?, d: Int) = get(k, d)
        override fun getLong(k: String?, d: Long) = get(k, d)
        override fun getFloat(k: String?, d: Float) = get(k, d)
        override fun getBoolean(k: String?, d: Boolean) = get(k, d)
        override fun contains(k: String?) = m.containsKey(k)
        override fun registerOnSharedPreferenceChangeListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun edit() = object : android.content.SharedPreferences.Editor {
            private fun put(k: String?, v: Any?) = apply { m[k!!] = v }
            override fun putString(k: String?, v: String?) = put(k, v)
            override fun putStringSet(k: String?, v: MutableSet<String>?) = put(k, v)
            override fun putInt(k: String?, v: Int) = put(k, v)
            override fun putLong(k: String?, v: Long) = put(k, v)
            override fun putFloat(k: String?, v: Float) = put(k, v)
            override fun putBoolean(k: String?, v: Boolean) = put(k, v)
            override fun remove(k: String?) = apply { m.remove(k) }
            override fun clear() = apply { m.clear() }
            override fun commit() = true
            override fun apply() {}
        }
    }
}
