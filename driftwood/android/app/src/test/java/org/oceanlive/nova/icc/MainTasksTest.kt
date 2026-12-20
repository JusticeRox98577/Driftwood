package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** One Driftwood main screen, never a pile of HOME tasks (MainTasks; the driving lock's 100+ stacked tasks). */
class MainTasksTest {
    private val main = "org.oceanlive.nova.ui.MainActivity"
    private fun row(id: Int, base: Boolean = true, top: Boolean = true) = MainTasks.TaskRow(id, base, top)

    @Test fun aNewMainScreenClosesEveryOtherOne() {
        val tasks = listOf(row(5), row(6), row(7, base = false), row(8, top = false))
        // 8 has a Park-only screen (Prime Video, Dog Mode, Cast) over its main screen: left alone, not killed
        assertEquals(listOf(5), MainTasks.extraTasks(6, tasks))
        assertEquals("live ones that Recents doesn't list too", listOf(5, 11), MainTasks.extraTasks(6, tasks, listOf(11, 6, 5, 8)))
        assertEquals(emptyList<Int>(), MainTasks.extraTasks(6, listOf(row(6))))
        // a pile of 120: all but the new one go
        val pile = (1..120).map { row(it) }
        assertEquals(119, MainTasks.extraTasks(120, pile).size)
    }

    @Test fun onlyAPlainRaiseReusesTheExistingScreen() {
        assertTrue(MainTasks.plainMainStart(main, hasExtras = false))
        assertFalse(MainTasks.plainMainStart(main, hasExtras = true))
        assertFalse(MainTasks.plainMainStart("org.oceanlive.nova.ui.PrimeVideoActivity", hasExtras = false))
        assertFalse(MainTasks.plainMainStart(null, hasExtras = false))
        // the other Driftwood build: the same class in another package is not ours
        assertTrue(MainTasks.plainMainStart(main, false, "org.oceanlive.nova.icc", "org.oceanlive.nova.icc"))
        assertFalse(MainTasks.plainMainStart(main, false, "org.oceanlive.nova", "org.oceanlive.nova.icc"))
    }

    @Test fun theExistingScreenOnlyWhenItIsOnTop() {
        assertEquals(4, MainTasks.frontTask(listOf(row(3, base = false), row(4))))
        // something opened over the main screen (a Park-only screen): started as before, which closes it
        assertNull(MainTasks.frontTask(listOf(row(4, top = false))))
        assertNull(MainTasks.frontTask(emptyList()))
    }

    @Test fun theLaunchesAndTheActivityUseIt() {
        val base = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
        fun src(p: String) = File(base, "org/oceanlive/nova/$p").readText()
        assertTrue(src("ui/MainActivity.kt").contains("MainTasks.onCreate(this)"))
        assertTrue(src("ui/MainActivity.kt").contains("MainTasks.onDestroy(this)"))
        assertEquals(2, Regex("""MainTasks\.frontExisting\(context, intent\)""").findAll(src("icc/NovaLaunch.kt")).count())
        assertTrue(src("icc/BackButtonService.kt").contains("MainTasks.frontExisting(this, i)"))
    }

    /** The manifest keeps the main screen one task: singleTask, HOME, and nothing that makes one task per start. */
    @Test fun theManifestKeepsOneMainTask() {
        val xml = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml")).first { it.exists() }.readText()
        val act = Regex("""<activity\b(?:(?!</activity>).)*?android:name="\.ui\.MainActivity"(?:(?!</activity>).)*</activity>""",
            RegexOption.DOT_MATCHES_ALL).find(xml)!!.value
        assertTrue(act.contains("""android:launchMode="singleTask""""))
        assertTrue(act.contains("android.intent.category.HOME"))
        for (bad in listOf("documentLaunchMode", "singleInstancePerTask", "standard\"", "singleTop\"", "allowTaskReparenting"))
            assertFalse("MainActivity has $bad", act.contains(bad))
        // turning the screen keeps the same activity (no new instance, no new task)
        assertTrue(act.contains("orientation|screenSize"))
    }
}
