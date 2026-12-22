package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Test

class StoreTest {
    private val json = """{"built":1,"apps":[
        {"p":"org.mozilla.fennec_fdroid","n":"Fennec F-Droid","s":"Web browser","c":["Internet"],"v":"161.0.0","vc":161000,"z":137807256,"u":"https://f-droid.org/repo/f.apk","t":5},
        {"p":"org.videolan.vlc","n":"VLC","s":"Video and music player","c":["Multimedia"],"v":"3.7.2","vc":13070200,"z":51460280,"u":"https://f-droid.org/repo/v.apk","t":6},
        {"p":"net.osmand.plus","n":"OsmAnd~","s":"Offline maps and navigation","c":["Navigation","Internet"],"v":"5.4.11","vc":5411,"z":1,"u":"https://f-droid.org/repo/o.apk","t":7}]}"""

    @Test fun parsesAndCountsCategories() {
        val c = Store.parse(json)
        assertEquals(3, c.apps.size)
        assertEquals("Internet", c.categories.first())
        assertEquals(161000L, c.apps[0].versionCode)
    }

    @Test fun searchMatchesEveryWordAndRanksNames() {
        val apps = Store.parse(json).apps
        assertEquals(listOf("VLC"), Store.search(apps, "vlc", null).map { it.name })
        assertEquals(listOf("OsmAnd~"), Store.search(apps, "offline maps", null).map { it.name })
        assertEquals(listOf("Fennec F-Droid", "OsmAnd~"), Store.search(apps, "", "Internet").map { it.name })
        assertEquals(emptyList<String>(), Store.search(apps, "vlc", "Navigation").map { it.name })
    }

    @Test fun installJobIds() {
        assertEquals("store:org.videolan.vlc", Store.jobId("org.videolan.vlc"))
        assertEquals("org.videolan.vlc", Store.pkgOfJob(Store.jobId("org.videolan.vlc")))
        org.junit.Assert.assertNull(Store.pkgOfJob("file:org.videolan.vlc"))
        org.junit.Assert.assertNull(Store.pkgOfJob("store:"))
    }

    @Test fun readsTheFilesHash() {
        val a = Store.parse("""{"built":1,"apps":[{"p":"a.b","n":"A","s":"","c":[],"v":"1","vc":1,"z":1,"u":"https://x.org/a.apk","t":1,"h":"${"ab".repeat(32)}"},
            {"p":"a.c","n":"B","s":"","c":[],"v":"1","vc":1,"z":1,"u":"https://x.org/b.apk","t":1}]}""").apps
        assertEquals("ab".repeat(32), a[0].sha256)
        org.junit.Assert.assertNull(a[1].sha256)
    }

    @Test fun oneRowPerAppTheNewest() {
        val rows = listOf("a" to 3L, "b" to 1L, "a" to 5L)
        assertEquals(listOf("a" to 5L, "b" to 1L), Store.newest(rows, { it.first }, { it.second }))
    }

    @Test fun aCatalogCutShortIsFetchedAgain() {
        val f = java.io.File.createTempFile("catalog", ".json")
        try {
            f.writeText(json.take(120))                                       // written half, then the car went off
            var asked = 0
            assertEquals(3, Store.load(f, refresh = false, now = f.lastModified()) { asked++; it.writeText(json) }.apps.size)
            assertEquals(1, asked)
            // whole and fresh: no download; offline with an old copy: the old copy
            assertEquals(3, Store.load(f, refresh = false, now = f.lastModified()) { error("not needed") }.apps.size)
            assertEquals(3, Store.load(f, refresh = true, now = f.lastModified()) { throw java.io.IOException("offline") }.apps.size)
        } finally { f.delete() }
    }
}
