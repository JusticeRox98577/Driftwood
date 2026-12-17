package org.oceanlive.nova.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallSessionsTest {
    private fun s(id: Int, active: Boolean, pkg: String?) = InstallSessions.Seen(id, active, pkg)

    @Test fun abandonsEveryInactiveSessionWhateverItsPackage() {
        val sessions = listOf(s(1, false, "com.coastplay"), s(2, true, "org.oceanlive.nova"), s(3, false, null),
            s(4, false, "com.amazon.avod.thirdpartyclient"))
        assertEquals(listOf(1, 3, 4), InstallSessions.toAbandon(sessions))
        assertEquals(emptyList<Int>(), InstallSessions.toAbandon(listOf(s(5, true, "com.coastplay"))))
        assertEquals(emptyList<Int>(), InstallSessions.toAbandon(emptyList()))
    }

    @Test fun leavesThisProcessesNewSessionsAlone() {
        // a parallel install's session, created and not yet opened (inactive), is not abandoned
        val sessions = listOf(s(1, false, "com.coastplay"), s(7, false, "com.amazon.avod.thirdpartyclient"))
        assertEquals(listOf(1), InstallSessions.toAbandon(sessions, mine = setOf(7)))
    }

    @Test fun seesAStaleInstallScreen() {
        val dump = """
            |  Stack #1: type=standard mode=fullscreen
            |    * TaskRecord{5a1c2f8 #31 A=com.android.packageinstaller U=0 StackId=1 sz=1}
            |      * Hist #0: ActivityRecord{c3b1a7e u0 com.android.packageinstaller/.PackageInstallerActivity t31}
            |        realActivity=com.android.packageinstaller/.PackageInstallerActivity
            """.trimMargin()
        assertTrue(InstallSessions.installerHasTask(dump))
        assertTrue(InstallSessions.installerHasTask("    realActivity=com.android.packageinstaller/.InstallStaging"))
    }

    @Test fun noInstallerTask() {
        val dump = """
            |    * TaskRecord{1 #2 A=org.oceanlive.nova U=0 StackId=0 sz=1}
            |      realActivity=org.oceanlive.nova/.MainActivity
            |  mFocusedActivity: none
            |  Receiver com.android.packageinstaller/.PackageInstalledReceiver
            |    * TaskRecord{2 #3 A=com.android.packageinstaller.helper U=0 sz=1}
            """.trimMargin()
        assertFalse(InstallSessions.installerHasTask(dump))
        assertFalse(InstallSessions.installerHasTask(""))
    }
}
