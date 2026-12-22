package org.oceanlive.nova

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class SecretPrefsTest {
    /** Preferences in memory; [saves] false: nothing gets onto the disk (it is full, or the car went off). */
    internal class Fake(vararg start: Pair<String, Any>, val saves: Boolean = true) : SharedPreferences {
        val map = LinkedHashMap<String, Any>().apply { putAll(start) }
        override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)
        override fun getString(k: String, d: String?) = map[k] as String? ?: d
        override fun getStringSet(k: String, d: MutableSet<String>?) = d
        override fun getInt(k: String, d: Int) = map[k] as Int? ?: d
        override fun getLong(k: String, d: Long) = map[k] as Long? ?: d
        override fun getFloat(k: String, d: Float) = d
        override fun getBoolean(k: String, d: Boolean) = map[k] as Boolean? ?: d
        override fun contains(k: String) = k in map
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit() = object : SharedPreferences.Editor {
            val put = LinkedHashMap<String, Any>(); val gone = HashSet<String>()
            private fun set(k: String, v: Any?) = apply { if (v == null) gone.add(k) else put[k] = v }
            override fun putString(k: String, v: String?) = set(k, v)
            override fun putStringSet(k: String, v: MutableSet<String>?) = set(k, v)
            override fun putInt(k: String, v: Int) = set(k, v)
            override fun putLong(k: String, v: Long) = set(k, v)
            override fun putFloat(k: String, v: Float) = set(k, v)
            override fun putBoolean(k: String, v: Boolean) = set(k, v)
            override fun remove(k: String) = apply { gone.add(k) }
            override fun clear() = apply { gone.addAll(map.keys) }
            override fun commit(): Boolean { if (saves) { map.keys.removeAll(gone); map.putAll(put) }; return saves }
            override fun apply() { commit() }
        }
    }

    @Test fun movesOnlyTheSecrets() {
        val from = Fake("libraryId" to "0123", "remoteDiag" to true, "adbBridgePort" to 7000, "adbBridgeUntil" to 5L, "mode" to "AI_BOX")
        val to = Fake()
        SecretPrefs.move(from, to)
        assertEquals(mapOf("libraryId" to "0123", "remoteDiag" to true, "adbBridgePort" to 7000, "adbBridgeUntil" to 5L), to.map)
        assertEquals(mapOf<String, Any>("mode" to "AI_BOX"), from.map)
        SecretPrefs.move(from, to)                                             // again: nothing to do
        assertEquals("0123", to.getString("libraryId", null))
    }

    @Test fun nothingIsLostWhenItCantBeSaved() {
        val from = Fake("libraryId" to "0123")
        SecretPrefs.move(from, Fake(saves = false))
        assertEquals("0123", from.getString("libraryId", null))
    }

    /** What an owner updating from an older version has: the ID and approval, the ABRP codes, the bridge. Never lost. */
    @Test fun theyAreStillThereWhenTheAppEndsInTheMiddle() {
        val old = arrayOf("libraryId" to "0123", "abrpToken" to "t", "abrpKey" to "k", "adbBridgeHost" to "192.0.2.10", "adbBridgePort" to 7000)
        // before the new file was written: everything is still in the old one, and the next start moves it
        val none = Fake(saves = false); val from = Fake(*old)
        SecretPrefs.move(from, none)
        assertEquals(old.toMap(), from.map); assertTrue(none.map.isEmpty())
        // after it was written, before the old one was cleared: both have it
        val to = Fake(); val stuck = Fake(*old, saves = false)
        SecretPrefs.move(stuck, to)
        assertEquals(old.toMap(), to.map); assertEquals(old.toMap(), stuck.map)
        // the next start: the owner's change since then stays, and the old file is cleared
        to.edit().putString("abrpToken", "t2").apply()
        val next = Fake(*old)
        SecretPrefs.move(next, to)
        assertEquals(old.toMap() + ("abrpToken" to "t2"), to.map)
        assertTrue(next.map.isEmpty())
    }

    @Test fun theNewValueWins() {
        val from = Fake("libraryId" to "old"); val to = Fake("libraryId" to "new")
        SecretPrefs.move(from, to)
        assertEquals("new", to.getString("libraryId", null))
        assertTrue(from.map.isEmpty())
    }

    /** Both backup rule files (up to Android 11, and 12 on: cloud and phone-to-phone) leave the secrets out. */
    @Test fun noBackupHoldsThem() {
        val res = listOf(File("src/main/res/xml"), File("app/src/main/res/xml")).first { it.isDirectory }
        var lists = 0
        for (name in listOf("backup_rules.xml", "data_extraction_rules.xml")) {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(res, name))
            for (tag in listOf("full-backup-content", "cloud-backup", "device-transfer")) {
                val nodes = doc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val ex = (nodes.item(i) as Element).getElementsByTagName("exclude")
                    val paths = (0 until ex.length).map { (ex.item(it) as Element).getAttribute("path") }
                    assertTrue("$name $tag: $paths", "${SecretPrefs.FILE}.xml" in paths); lists++
                }
            }
        }
        assertTrue(lists >= 2)
    }
}
